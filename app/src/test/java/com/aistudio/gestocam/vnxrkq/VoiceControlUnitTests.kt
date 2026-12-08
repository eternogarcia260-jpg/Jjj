package com.aistudio.gestocam.vnxrkq

import android.Manifest
import android.app.Application
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor
import com.aistudio.gestocam.vnxrkq.data.GesturePreferencesRepository
import com.aistudio.gestocam.vnxrkq.model.DetectionSource
import com.aistudio.gestocam.vnxrkq.model.DeviceAction
import com.aistudio.gestocam.vnxrkq.model.VoiceProtectionMode
import com.aistudio.gestocam.vnxrkq.model.WandPointerMode
import com.aistudio.gestocam.vnxrkq.service.DetectorCoordinator
import com.aistudio.gestocam.vnxrkq.ui.MainUiState
import com.aistudio.gestocam.vnxrkq.ui.screens.DetectorScreen
import com.aistudio.gestocam.vnxrkq.ui.theme.GestoCamTheme
import com.aistudio.gestocam.vnxrkq.vision.HandModelManager
import com.aistudio.gestocam.vnxrkq.vision.HandModelState
import com.aistudio.gestocam.vnxrkq.voice.AppLaunchMatcher
import com.aistudio.gestocam.vnxrkq.voice.InstalledAppCandidate
import com.aistudio.gestocam.vnxrkq.voice.PreVadGate
import com.aistudio.gestocam.vnxrkq.voice.VoiceActionTarget
import com.aistudio.gestocam.vnxrkq.voice.VoiceCommandParser
import com.aistudio.gestocam.vnxrkq.voice.VoiceGrammarBuilder
import com.aistudio.gestocam.vnxrkq.voice.VoiceJsonDecoder
import com.aistudio.gestocam.vnxrkq.voice.VoiceModelManager
import com.aistudio.gestocam.vnxrkq.voice.VoiceModelState
import com.aistudio.gestocam.vnxrkq.voice.VoiceParseDecision
import com.aistudio.gestocam.vnxrkq.voice.VoiceRecognitionPayload
import com.aistudio.gestocam.vnxrkq.voice.VoiceTextNormalizer
import com.aistudio.gestocam.vnxrkq.voice.VoiceWordToken
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.ServerSocket
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VoiceControlUnitTests {

  @get:Rule val composeTestRule = createComposeRule()

  @Test
  fun normalizerAndGrammarBuilderIncludeSystemAppCommandsAndUnk() {
    assertEquals("abre youtube", VoiceTextNormalizer.normalize(" ¡Ábre YouTube! "))
    assertEquals("menu principal", VoiceTextNormalizer.normalize("Menú  principal"))

    val grammar = VoiceGrammarBuilder.buildGrammarJson(listOf("YouTube", "WhatsApp", "Camara"))
    assertTrue(grammar.startsWith("["))
    assertTrue(grammar.endsWith("]"))
    assertTrue(grammar.contains("\"ir atras\""))
    assertTrue(grammar.contains("\"gesto ir atras\""))
    assertTrue(grammar.contains("\"abre youtube\""))
    assertTrue(grammar.contains("\"gesto abre whatsapp\""))
    assertTrue(grammar.contains("\"[unk]\""))
  }

  @Test
  fun jsonDecoderParsesWordsConfidencesAndPartial() {
    val json =
      """
      {
        "result": [
          {"conf": 0.94, "end": 0.45, "start": 0.12, "word": "abre"},
          {"conf": 0.89, "end": 0.98, "start": 0.48, "word": "youtube"}
        ],
        "text": "abre youtube"
      }
      """
        .trimIndent()

    val decoded = VoiceJsonDecoder.decodeFinalResult(json)
    assertEquals("abre youtube", decoded.text)
    assertEquals(2, decoded.words.size)
    assertEquals("abre", decoded.words[0].word)
    assertEquals(0.94f, decoded.words[0].confidence, 0.001f)
    assertEquals("youtube", decoded.words[1].word)
    assertEquals(0.89f, decoded.words[1].confidence, 0.001f)

    assertEquals("ir atras", VoiceJsonDecoder.decodePartialText("""{"partial":"ir atras"}"""))
    assertEquals("", VoiceJsonDecoder.decodeFinalResult(null).text)
  }

  @Test
  fun parserExecutesSystemNavigationAndAppLaunchAndProtectsSpeakerAudio() {
    val backPayload =
      VoiceRecognitionPayload(
        text = "ir atrás",
        words =
          listOf(
            VoiceWordToken("ir", 0.91f, 0.1f, 0.25f),
            VoiceWordToken("atrás", 0.93f, 0.25f, 0.55f),
          ),
      )

    // Quiet room: direct command succeeds under ADAPTIVE_SPEAKER_GUARD
    val quietDecision =
      VoiceCommandParser.evaluate(
        payload = backPayload,
        protectionMode = VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD,
        isSpeakerMediaPlaying = false,
        hasHeadphones = false,
        continuousSpeechMs = 650L,
      )
    assertTrue(quietDecision is VoiceParseDecision.Accepted)
    assertEquals(
      VoiceActionTarget.SystemAction(DeviceAction.GLOBAL_BACK),
      (quietDecision as VoiceParseDecision.Accepted).intent.target,
    )

    // Speaker video/audio playing without headphones: direct command without "gesto" MUST be rejected
    val speakerDirectRejected =
      VoiceCommandParser.evaluate(
        payload = backPayload,
        protectionMode = VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD,
        isSpeakerMediaPlaying = true,
        hasHeadphones = false,
        continuousSpeechMs = 650L,
      )
    assertTrue(speakerDirectRejected is VoiceParseDecision.Rejected)

    // Same speaker scenario WITH headphones: user wears headphones, direct command allowed!
    val headphoneDirectAccepted =
      VoiceCommandParser.evaluate(
        payload = backPayload,
        protectionMode = VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD,
        isSpeakerMediaPlaying = true,
        hasHeadphones = true,
        continuousSpeechMs = 650L,
      )
    assertTrue(headphoneDirectAccepted is VoiceParseDecision.Accepted)

    // Speaker playing without headphones WITH wake word "gesto" + high confidence: ACCEPTED!
    val wakePayload =
      VoiceRecognitionPayload(
        text = "gesto abre youtube",
        words =
          listOf(
            VoiceWordToken("gesto", 0.92f, 0.1f, 0.4f),
            VoiceWordToken("abre", 0.95f, 0.4f, 0.7f),
            VoiceWordToken("youtube", 0.90f, 0.7f, 1.1f),
          ),
      )
    val speakerWakeAccepted =
      VoiceCommandParser.evaluate(
        payload = wakePayload,
        protectionMode = VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD,
        isSpeakerMediaPlaying = true,
        hasHeadphones = false,
        continuousSpeechMs = 1100L,
      )
    assertTrue(speakerWakeAccepted is VoiceParseDecision.Accepted)
    val intent = (speakerWakeAccepted as VoiceParseDecision.Accepted).intent
    assertTrue(intent.usedWakeWord)
    assertEquals(VoiceActionTarget.LaunchAppQuery("youtube"), intent.target)
  }

  @Test
  fun parserRejectsUnkLowConfidenceSustainedMonologueAndMapsWandModes() {
    val unkDecision =
      VoiceCommandParser.evaluate(
        payload = VoiceRecognitionPayload("abre [unk]"),
        protectionMode = VoiceProtectionMode.DIRECT,
        isSpeakerMediaPlaying = false,
        hasHeadphones = false,
        continuousSpeechMs = 800L,
      )
    assertTrue(unkDecision is VoiceParseDecision.Rejected)

    val lowConfDecision =
      VoiceCommandParser.evaluate(
        payload =
          VoiceRecognitionPayload(
            text = "ir atrás",
            words = listOf(VoiceWordToken("ir", 0.42f, 0f, 0.2f), VoiceWordToken("atras", 0.50f, 0.2f, 0.4f)),
          ),
        protectionMode = VoiceProtectionMode.DIRECT,
        isSpeakerMediaPlaying = false,
        hasHeadphones = false,
        continuousSpeechMs = 500L,
      )
    assertTrue(lowConfDecision is VoiceParseDecision.Rejected)

    val monologueDecision =
      VoiceCommandParser.evaluate(
        payload = VoiceRecognitionPayload("menú principal"),
        protectionMode = VoiceProtectionMode.DIRECT,
        isSpeakerMediaPlaying = false,
        hasHeadphones = false,
        continuousSpeechMs = 3400L,
      )
    assertTrue(monologueDecision is VoiceParseDecision.Rejected)

    val wandDecision =
      VoiceCommandParser.evaluate(
        payload = VoiceRecognitionPayload("solo puntero"),
        protectionMode = VoiceProtectionMode.DIRECT,
        isSpeakerMediaPlaying = false,
        hasHeadphones = false,
        continuousSpeechMs = 700L,
      )
    assertTrue(wandDecision is VoiceParseDecision.Accepted)
    assertEquals(
      VoiceActionTarget.SetWandMode(WandPointerMode.ALWAYS_ON),
      (wandDecision as VoiceParseDecision.Accepted).intent.target,
    )
  }

  @Test
  fun appLaunchMatcherResolvesAliasesTyposAndIgnoresUnrelated() {
    val candidates =
      listOf(
        InstalledAppCandidate(
          packageName = "com.google.android.youtube",
          activityName = "com.google.android.youtube.HomeActivity",
          displayLabel = "YouTube",
          normalizedLabel = "youtube",
          spokenAliases = AppLaunchMatcher.aliasesFor("com.google.android.youtube", "youtube"),
          isSystemApp = false,
        ),
        InstalledAppCandidate(
          packageName = "com.whatsapp",
          activityName = "com.whatsapp.Main",
          displayLabel = "WhatsApp",
          normalizedLabel = "whatsapp",
          spokenAliases = AppLaunchMatcher.aliasesFor("com.whatsapp", "whatsapp"),
          isSystemApp = false,
        ),
        InstalledAppCandidate(
          packageName = "com.spotify.music",
          activityName = "com.spotify.music.MainActivity",
          displayLabel = "Spotify",
          normalizedLabel = "spotify",
          spokenAliases = AppLaunchMatcher.aliasesFor("com.spotify.music", "spotify"),
          isSystemApp = false,
        ),
      )

    assertEquals("com.google.android.youtube", AppLaunchMatcher.findBestMatch("yutub", candidates)?.candidate?.packageName)
    assertEquals("com.whatsapp", AppLaunchMatcher.findBestMatch("wasap", candidates)?.candidate?.packageName)
    assertEquals("com.spotify.music", AppLaunchMatcher.findBestMatch("espotifai", candidates)?.candidate?.packageName)
    assertEquals("com.google.android.youtube", AppLaunchMatcher.findBestMatch("youtbe", candidates)?.candidate?.packageName)
    assertNull(AppLaunchMatcher.findBestMatch("calculadira x", candidates))
  }

  @Test
  fun preVadGateSkipsSilenceFeedsSpeechAndFlushesAfterHangover() {
    val gate = PreVadGate(minThresholdRms = 260f, hangoverMs = 700L)
    val silence = ShortArray(1600) { 12 }
    // Generate speech-band ~450 Hz sine wave with RMS > 2000 (ZCR ~ 0.056)
    val speech =
      ShortArray(1600) { i ->
        (4500.0 * sin(2.0 * PI * 450.0 * i / 16000.0)).toInt().toShort()
      }

    val s1 = gate.analyzeChunk(silence, silence.size, nowElapsedMs = 1000L)
    assertFalse(s1.shouldFeedRecognizer)
    assertFalse(s1.flushUtterance)

    val v1 = gate.analyzeChunk(speech, speech.size, nowElapsedMs = 1100L)
    assertTrue(v1.shouldFeedRecognizer)
    assertTrue(v1.isSpeechActive)

    val h1 = gate.analyzeChunk(silence, silence.size, nowElapsedMs = 1500L)
    assertTrue(h1.shouldFeedRecognizer)
    assertFalse(h1.flushUtterance)

    val flush = gate.analyzeChunk(silence, silence.size, nowElapsedMs = 2000L)
    assertFalse(flush.shouldFeedRecognizer)
    assertTrue(flush.flushUtterance)
    assertFalse(flush.isSpeechActive)
  }

  @Test
  fun voiceModelManagerValidatesArchivesAndRejectsMaliciousOrHtml() {
    val tmpDir = createTempDir(prefix = "vosk_test_")
    try {
      // 1. Valid archive with top-level folder wrapper
      val validZip = File(tmpDir, "valid.zip")
      ZipOutputStream(FileOutputStream(validZip)).use { zos ->
        listOf(
          "vosk-model-small-es-0.42/am/final.mdl" to ByteArray(256) { 7 },
          "vosk-model-small-es-0.42/conf/mfcc.conf" to "--use-energy=false\n".toByteArray(),
          "vosk-model-small-es-0.42/graph/HCLr.fst" to ByteArray(64) { 1 },
          "vosk-model-small-es-0.42/graph/Gr.fst" to ByteArray(64) { 2 },
        ).forEach { (name, data) ->
          zos.putNextEntry(ZipEntry(name))
          zos.write(data)
          zos.closeEntry()
        }
      }
      val destOk = File(tmpDir, "out_ok")
      val okResult = VoiceModelManager.extractAndValidateZip(validZip, destOk)
      assertTrue(okResult.errorReason ?: "valid expected", okResult.valid)
      assertTrue(File(destOk, "am/final.mdl").isFile)
      assertTrue(File(destOk, "graph/HCLr.fst").isFile)

      // 2. HTML captive portal masquerading as zip
      val htmlFile = File(tmpDir, "portal.zip")
      htmlFile.writeText("<html><body>Captive Portal Login</body></html>")
      val htmlRes = VoiceModelManager.extractAndValidateZip(htmlFile, File(tmpDir, "out_html"))
      assertFalse(htmlRes.valid)

      // 3. Zip-Slip path traversal
      val slipZip = File(tmpDir, "slip.zip")
      ZipOutputStream(FileOutputStream(slipZip)).use { zos ->
        zos.putNextEntry(ZipEntry("../../evil.sh"))
        zos.write("rm -rf".toByteArray())
        zos.closeEntry()
      }
      val slipRes = VoiceModelManager.extractAndValidateZip(slipZip, File(tmpDir, "out_slip"))
      assertFalse(slipRes.valid)

      // 4. Incomplete archive missing am/final.mdl
      val missingMdlZip = File(tmpDir, "incomplete.zip")
      ZipOutputStream(FileOutputStream(missingMdlZip)).use { zos ->
        zos.putNextEntry(ZipEntry("conf/mfcc.conf"))
        zos.write("--sample-frequency=16000\n".toByteArray())
        zos.closeEntry()
      }
      val incRes = VoiceModelManager.extractAndValidateZip(missingMdlZip, File(tmpDir, "out_inc"))
      assertFalse(incRes.valid)
    } finally {
      tmpDir.deleteRecursively()
    }
  }

  @Test
  fun preferencesRepositoryPersistsVoiceSettingsAndExecutorRecordsAppLaunch() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Application>()
    val repo = GesturePreferencesRepository(context)

    val t1 = repo.cacheVoiceControlEnabledFast(true)
    val t2 = repo.cacheVoiceProtectionModeFast(VoiceProtectionMode.ALWAYS_WAKE_WORD)
    assertTrue(repo.setVoiceControlEnabled(true, t1))
    assertTrue(repo.setVoiceProtectionMode(VoiceProtectionMode.ALWAYS_WAKE_WORD, t2))

    val snapshot = repo.readInitialSnapshot()
    assertTrue(snapshot.calibration.enableVoiceControl)
    assertEquals(VoiceProtectionMode.ALWAYS_WAKE_WORD, snapshot.calibration.voiceProtectionMode)

    DeviceActionExecutor.clearBufferedEventsForTest()
    val intent = Intent(Intent.ACTION_MAIN).apply { setPackage("com.example.demo") }
    val event =
      DeviceActionExecutor.executeLaunchApp(
        context = context,
        appLabel = "DemoApp",
        launchIntent = intent,
        confidence = 0.93f,
        hapticEnabled = false,
      )
    assertEquals(DeviceAction.LAUNCH_APP, event.action)
    assertEquals(DetectionSource.VOSK_VOICE, event.source)
    assertNotNull(event.gestureLabel)
    assertTrue(event.gestureLabel.contains("DemoApp"))
  }

  @Test
  fun detectorCoordinatorAutoDownloadsVoiceModelOnFirstInitAlongsideHandModel() {
    val context = ApplicationProvider.getApplicationContext<Application>()
    DetectorCoordinator.shutdown(context)
    VoiceModelManager.deleteLocalModel(context)

    val baos = ByteArrayOutputStream()
    ZipOutputStream(baos).use { zos ->
      val largeMdl = ByteArray(520_000) { 7 }
      listOf(
        "vosk-model-small-es-0.42/am/final.mdl" to largeMdl,
        "vosk-model-small-es-0.42/conf/mfcc.conf" to "--use-energy=false\n".toByteArray(),
        "vosk-model-small-es-0.42/graph/HCLr.fst" to ByteArray(256) { 1 },
        "vosk-model-small-es-0.42/graph/Gr.fst" to ByteArray(256) { 2 },
      ).forEach { (name, data) ->
        zos.putNextEntry(ZipEntry(name))
        zos.write(data)
        zos.closeEntry()
      }
    }
    val zipBytes = baos.toByteArray()

    val server = ServerSocket(0)
    val serverThread =
      thread(start = true) {
        runCatching {
          server.accept().use { socket ->
            val reader = socket.getInputStream().bufferedReader()
            while (true) {
              val line = reader.readLine() ?: break
              if (line.isEmpty()) break
            }
            val headers =
              "HTTP/1.1 200 OK\r\n" +
                "Content-Type: application/zip\r\n" +
                "Content-Length: ${zipBytes.size}\r\n" +
                "Connection: close\r\n\r\n"
            socket.getOutputStream().apply {
              write(headers.toByteArray(Charsets.US_ASCII))
              write(zipBytes)
              flush()
            }
          }
        }
      }

    try {
      VoiceModelManager.modelUrlsOverride =
        listOf("http://127.0.0.1:${server.localPort}/vosk-model-small-es-0.42.zip")
      HandModelManager.modelUrlsOverride =
        listOf("http://127.0.0.1:1/unreachable-hand.task")

      DetectorCoordinator.ensureInitialized(context)

      val deadline = System.currentTimeMillis() + 5000L
      while (VoiceModelManager.state.value !is VoiceModelState.Ready &&
        System.currentTimeMillis() < deadline
      ) {
        Thread.sleep(30L)
      }

      assertTrue(
        "DetectorCoordinator.ensureInitialized must auto-download Vosk voice model on first open; got=${VoiceModelManager.state.value}",
        VoiceModelManager.state.value is VoiceModelState.Ready,
      )
      assertTrue(VoiceModelManager.hasUsableModel(context))
    } finally {
      VoiceModelManager.modelUrlsOverride = null
      HandModelManager.modelUrlsOverride = null
      runCatching { server.close() }
      serverThread.join(1000L)
      DetectorCoordinator.shutdown(context)
      VoiceModelManager.deleteLocalModel(context)
    }
  }

  @Test
  fun detectorScreenExposesQuickVoiceToggleControlesCardAndAuthWifiPolicyForBothModels() {
    val context = ApplicationProvider.getApplicationContext<Application>()
    val app = context.applicationContext as Application
    shadowOf(app).grantPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)

    var voiceToggledTo: Boolean? = null
    composeTestRule.setContent {
      GestoCamTheme(darkTheme = true) {
        DetectorScreen(
          uiState =
            MainUiState(
              isStateHydrated = true,
              isDetectorActive = false,
              isAccessibilityEnabled = true,
              handModelState = HandModelState.Ready("Descargado", 7_800_000L),
              voiceModelState = VoiceModelState.Downloading(0.42f),
              voiceControlEnabled = false,
            ),
          isWideLayout = false,
          suppressAutoStart = true,
          onStartDetector = {},
          onStopDetector = {},
          onToggleSoftPause = {},
          onToggleBackground = {},
          onDownloadHandModel = {},
          onToggleVoiceControl = { voiceToggledTo = it },
        )
      }
    }
    composeTestRule.waitForIdle()

    // Quick voice button and HUD download mic indicator are visible directly on Camera screen
    composeTestRule.onNodeWithTag("hud_voice_mic_icon").assertIsDisplayed()
    composeTestRule.onNodeWithTag("quick_voice_toggle_button").assertIsDisplayed().performClick()
    assertEquals(true, voiceToggledTo)

    // Controles tab exposes VoiceControlCard + switch alongside wand & background
    composeTestRule.onNodeWithTag("nav_tab_controls").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("background_service_switch").assertIsDisplayed()
    composeTestRule.onNodeWithTag("wand_pointer_card").assertIsDisplayed()
    composeTestRule.onNodeWithTag("voice_control_card").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("voice_control_switch").performScrollTo().assertIsDisplayed()

    // Autorizacion tab exposes mic, voice model, AND keeps wifi_only_model_switch visible while voice downloads
    composeTestRule.onNodeWithTag("nav_tab_auth").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("auth_microphone_row").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("auth_voice_model_row").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("wifi_only_model_switch").performScrollTo().assertIsDisplayed()
  }
}
