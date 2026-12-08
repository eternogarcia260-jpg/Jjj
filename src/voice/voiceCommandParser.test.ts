import test from 'node:test';
import assert from 'node:assert/strict';
import {
  DeviceAction,
  VoiceProtectionMode,
  WandPointerMode,
} from '../model/gestureModels';
import {
  resolveWebVoiceLaunchTarget,
  VoiceCommandParser,
  VoiceGrammarBuilder,
  VoiceJsonDecoder,
  VoiceTextNormalizer,
} from './voiceCommandParser';

test('VoiceTextNormalizer strips diacritics, punctuation, and extra spaces', () => {
  assert.equal(VoiceTextNormalizer.normalize('¡Oye Gesto, abre Guía!'), 'oye gesto abre guia');
  assert.equal(VoiceTextNormalizer.normalize('  Ir   atrás... '), 'ir atras');
  assert.equal(VoiceTextNormalizer.normalize('   '), '');
});

test('VoiceGrammarBuilder includes wake-worded commands, launch phrases, and [unk]', () => {
  const phrases = VoiceGrammarBuilder.buildGrammarPhrases(['youtube', 'Controles']);
  assert.ok(phrases.includes('ir atras'));
  assert.ok(phrases.includes('gesto ir atras'));
  assert.ok(phrases.includes('oye gesto pausar video'));
  assert.ok(phrases.includes('abre youtube'));
  assert.ok(phrases.includes('gesto abre controles'));
  assert.ok(phrases.includes('[unk]'));

  const parsedJson = JSON.parse(VoiceGrammarBuilder.buildGrammarJson(['youtube'])) as string[];
  assert.ok(Array.isArray(parsedJson) && parsedJson.length > 10);
});

test('VoiceJsonDecoder decodes string JSON and Vosk object payloads defensively', () => {
  const fromStr = VoiceJsonDecoder.decodeResult(
    JSON.stringify({
      text: 'gesto ir atrás',
      result: [
        { word: 'gesto', conf: 0.94, start: 0.1, end: 0.4 },
        { word: 'ir', conf: 0.88, start: 0.4, end: 0.6 },
        { word: 'atrás', conf: 0.91, start: 0.6, end: 0.9 },
      ],
    }),
  );
  assert.equal(fromStr.text, 'gesto ir atrás');
  assert.equal(fromStr.words.length, 3);
  assert.equal(fromStr.words[0].confidence, 0.94);

  const fromObj = VoiceJsonDecoder.decodeResult({
    text: 'bajar pagina',
    result: [{ word: 'bajar', conf: 0.85 }],
  });
  assert.equal(fromObj.text, 'bajar pagina');
  assert.equal(fromObj.words[0].confidence, 0.85);

  assert.deepEqual(VoiceJsonDecoder.decodeResult('{broken'), { text: '', words: [] });
  assert.deepEqual(VoiceJsonDecoder.decodeResult(null), { text: '', words: [] });
});

test('VoiceCommandParser enforces ADAPTIVE_SPEAKER_GUARD, ALWAYS_WAKE_WORD, DIRECT, and monologue rejection', () => {
  const highWords = [
    { word: 'ir', confidence: 0.92, startSec: 0, endSec: 0.2 },
    { word: 'atras', confidence: 0.9, startSec: 0.2, endSec: 0.5 },
  ];

  // Speaker playing without headphones -> rejects direct command
  const blockedSpeaker = VoiceCommandParser.evaluate({
    payload: { text: 'ir atrás', words: highWords },
    protectionMode: VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD,
    isSpeakerMediaPlaying: true,
    hasHeadphones: false,
    continuousSpeechMs: 600,
  });
  assert.equal(blockedSpeaker.status, 'rejected');

  // With headphones connected -> allows direct command even while media plays
  const allowedHeadphones = VoiceCommandParser.evaluate({
    payload: { text: 'ir atrás', words: highWords },
    protectionMode: VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD,
    isSpeakerMediaPlaying: true,
    hasHeadphones: true,
    continuousSpeechMs: 600,
  });
  assert.equal(allowedHeadphones.status, 'accepted');
  if (allowedHeadphones.status === 'accepted') {
    assert.deepEqual(allowedHeadphones.intent.target, {
      kind: 'system_action',
      action: DeviceAction.GLOBAL_BACK,
    });
  }

  // Wake word bypasses speaker guard safely
  const wakeAccepted = VoiceCommandParser.evaluate({
    payload: {
      text: 'gesto pausar vídeo',
      words: [
        { word: 'gesto', confidence: 0.95, startSec: 0, endSec: 0.3 },
        { word: 'pausar', confidence: 0.9, startSec: 0.3, endSec: 0.6 },
        { word: 'vídeo', confidence: 0.88, startSec: 0.6, endSec: 0.9 },
      ],
    },
    protectionMode: VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD,
    isSpeakerMediaPlaying: true,
    hasHeadphones: false,
    continuousSpeechMs: 1100,
  });
  assert.equal(wakeAccepted.status, 'accepted');
  if (wakeAccepted.status === 'accepted') {
    assert.equal(wakeAccepted.intent.usedWakeWord, true);
    assert.deepEqual(wakeAccepted.intent.target, {
      kind: 'system_action',
      action: DeviceAction.MEDIA_PLAY_PAUSE,
    });
  }

  // ALWAYS_WAKE_WORD rejects without wake word even in silence
  const alwaysWakeRejected = VoiceCommandParser.evaluate({
    payload: { text: 'ir atrás', words: highWords },
    protectionMode: VoiceProtectionMode.ALWAYS_WAKE_WORD,
    isSpeakerMediaPlaying: false,
    hasHeadphones: true,
    continuousSpeechMs: 500,
  });
  assert.equal(alwaysWakeRejected.status, 'rejected');

  // DIRECT allows direct commands even during speaker playback
  const directAccepted = VoiceCommandParser.evaluate({
    payload: { text: 'bajar página', words: highWords },
    protectionMode: VoiceProtectionMode.DIRECT,
    isSpeakerMediaPlaying: true,
    hasHeadphones: false,
    continuousSpeechMs: 600,
  });
  assert.equal(directAccepted.status, 'accepted');

  // Long monologue (>2.8s) without wake word rejected
  const monologueRejected = VoiceCommandParser.evaluate({
    payload: { text: 'ir atrás', words: highWords },
    protectionMode: VoiceProtectionMode.DIRECT,
    isSpeakerMediaPlaying: false,
    hasHeadphones: false,
    continuousSpeechMs: 3400,
  });
  assert.equal(monologueRejected.status, 'rejected');

  // Low word confidence rejected
  const lowConfRejected = VoiceCommandParser.evaluate({
    payload: {
      text: 'ir atrás',
      words: [
        { word: 'ir', confidence: 0.95, startSec: 0, endSec: 0.2 },
        { word: 'atras', confidence: 0.32, startSec: 0.2, endSec: 0.5 },
      ],
    },
    protectionMode: VoiceProtectionMode.DIRECT,
    isSpeakerMediaPlaying: false,
    hasHeadphones: false,
    continuousSpeechMs: 500,
  });
  assert.equal(lowConfRejected.status, 'rejected');
});

test('VoiceCommandParser maps panel opens, wand modes, and external app queries accurately', () => {
  const openGuide = VoiceCommandParser.evaluate({
    payload: { text: 'oye gesto abre guía', words: [] },
    protectionMode: VoiceProtectionMode.ALWAYS_WAKE_WORD,
    isSpeakerMediaPlaying: false,
    hasHeadphones: false,
    continuousSpeechMs: 800,
  });
  assert.equal(openGuide.status, 'accepted');
  if (openGuide.status === 'accepted') {
    assert.deepEqual(openGuide.intent.target, { kind: 'navigate_tab', tab: 'guide' });
  }

  const wandMode = VoiceCommandParser.evaluate({
    payload: { text: 'solo puntero', words: [] },
    protectionMode: VoiceProtectionMode.DIRECT,
    isSpeakerMediaPlaying: false,
    hasHeadphones: false,
    continuousSpeechMs: 500,
  });
  assert.equal(wandMode.status, 'accepted');
  if (wandMode.status === 'accepted') {
    assert.deepEqual(wandMode.intent.target, {
      kind: 'set_wand_mode',
      mode: WandPointerMode.ALWAYS_ON,
    });
  }

  const youtube = resolveWebVoiceLaunchTarget('YouTube');
  assert.equal(youtube?.id, 'app_youtube');
  assert.equal(youtube?.kind, 'web_app');
});
