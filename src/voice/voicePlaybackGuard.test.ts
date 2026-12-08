import test from 'node:test';
import assert from 'node:assert/strict';
import {
  detectHeadphonesFromDeviceLabels,
  evaluateVoiceGuardSnapshot,
} from './voicePlaybackGuard';

test('detectHeadphonesFromDeviceLabels identifies headsets and excludes built-in speakers', () => {
  assert.equal(
    detectHeadphonesFromDeviceLabels([
      { kind: 'audiooutput', label: 'MacBook Pro Speakers (Built-in)' },
    ]),
    false,
  );
  assert.equal(
    detectHeadphonesFromDeviceLabels([
      { kind: 'audiooutput', label: 'Altavoz del dispositivo' },
    ]),
    false,
  );
  assert.equal(
    detectHeadphonesFromDeviceLabels([
      { kind: 'audiooutput', label: 'AirPods Pro Bluetooth' },
    ]),
    true,
  );
  assert.equal(
    detectHeadphonesFromDeviceLabels([
      { kind: 'audioinput', label: 'USB Headset Mic' },
      { kind: 'audiooutput', label: 'Sony WH-1000XM5 Headphones' },
    ]),
    true,
  );
});

test('evaluateVoiceGuardSnapshot flags speaker bleed risk unless headphones connected and respects 2s tail hold', () => {
  const playingSpeaker = evaluateVoiceGuardSnapshot({
    hasPlayingMediaElement: true,
    mediaSessionPlaying: false,
    hasHeadphonesConnected: false,
    lastActiveMediaElapsedMs: 1000,
    nowElapsedMs: 1000,
  });
  assert.equal(playingSpeaker.isMediaPlaying, true);
  assert.equal(playingSpeaker.isSpeakerBleedRisk, true);

  const playingHeadphones = evaluateVoiceGuardSnapshot({
    hasPlayingMediaElement: false,
    mediaSessionPlaying: true,
    hasHeadphonesConnected: true,
    lastActiveMediaElapsedMs: 1000,
    nowElapsedMs: 1000,
  });
  assert.equal(playingHeadphones.isMediaPlaying, true);
  assert.equal(playingHeadphones.isSpeakerBleedRisk, false);

  const withinTailHold = evaluateVoiceGuardSnapshot({
    hasPlayingMediaElement: false,
    mediaSessionPlaying: false,
    hasHeadphonesConnected: false,
    lastActiveMediaElapsedMs: 1000,
    nowElapsedMs: 2500,
  });
  assert.equal(withinTailHold.isMediaPlaying, true);
  assert.equal(withinTailHold.isSpeakerBleedRisk, true);

  const expiredTailHold = evaluateVoiceGuardSnapshot({
    hasPlayingMediaElement: false,
    mediaSessionPlaying: false,
    hasHeadphonesConnected: false,
    lastActiveMediaElapsedMs: 1000,
    nowElapsedMs: 3400,
  });
  assert.equal(expiredTailHold.isMediaPlaying, false);
  assert.equal(expiredTailHold.isSpeakerBleedRisk, false);
});
