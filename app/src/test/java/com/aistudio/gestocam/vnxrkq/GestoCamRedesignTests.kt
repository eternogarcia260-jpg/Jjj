package com.aistudio.gestocam.vnxrkq

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.aistudio.gestocam.vnxrkq.service.DetectorCoordinator
import com.aistudio.gestocam.vnxrkq.ui.MainUiState
import com.aistudio.gestocam.vnxrkq.ui.screens.DetectorScreen
import com.aistudio.gestocam.vnxrkq.ui.theme.GestoCamTheme
import com.aistudio.gestocam.vnxrkq.vision.HandModelManager
import com.aistudio.gestocam.vnxrkq.vision.HandModelState
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.ServerSocket
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GestoCamRedesignTests {

  @get:Rule val composeTestRule = createComposeRule()

  private fun buildDeflatedTaskZipBytes(entryPath: String = "nested/hand_landmarks.tflite"): ByteArray {
    val payload = ByteArray(120_000)
    kotlin.random.Random(42).nextBytes(payload)
    payload[0] = 0x18
    payload[1] = 0x00
    payload[2] = 0x00
    payload[3] = 0x00
    payload[4] = 'T'.code.toByte()
    payload[5] = 'F'.code.toByte()
    payload[6] = 'L'.code.toByte()
    payload[7] = '3'.code.toByte()

    val baos = ByteArrayOutputStream()
    ZipOutputStream(baos).use { zos ->
      zos.setLevel(Deflater.BEST_COMPRESSION)
      zos.putNextEntry(ZipEntry(entryPath))
      zos.write(payload)
      zos.closeEntry()
    }
    return baos.toByteArray()
  }

  private fun buildAlignedStoredTaskBytes(): ByteArray {
    val payload = ByteArray(120_000)
    kotlin.random.Random(99).nextBytes(payload)
    payload[0] = 0x18
    payload[1] = 0x00
    payload[2] = 0x00
    payload[3] = 0x00
    payload[4] = 'T'.code.toByte()
    payload[5] = 'F'.code.toByte()
    payload[6] = 'L'.code.toByte()
    payload[7] = '3'.code.toByte()

    val crcValue = CRC32().apply { update(payload) }.value
    val baos = ByteArrayOutputStream()
    // Prepend 2 NUL alignment bytes just like MediaPipe's official hand_landmarker.task
    baos.write(0)
    baos.write(0)
    ZipOutputStream(baos).use { zos ->
      val entry =
        ZipEntry("hand_detector.tflite").apply {
          method = ZipEntry.STORED
          size = payload.size.toLong()
          compressedSize = payload.size.toLong()
          crc = crcValue
        }
      zos.putNextEntry(entry)
      zos.write(payload)
      zos.closeEntry()
    }
    return baos.toByteArray()
  }

  @Test
  fun `hand model manager rejects captive portal html and validates nested deflated tflite zip`() {
    val context = ApplicationProvider.getApplicationContext<Context>()

    val htmlFile = File(context.cacheDir, "captive_portal.task").apply {
      val html = "<!DOCTYPE html><html><body>WiFi Login</body></html>"
      writeBytes((html + " ".repeat(60_000)).toByteArray(Charsets.UTF_8))
    }
    val htmlRes = HandModelManager.validateMediaPipeTaskFile(htmlFile)
    assertFalse(htmlRes.valid)
    assertTrue(
      "Expected captive portal hint in '${htmlRes.errorReason}'",
      htmlRes.errorReason?.contains("Wi-Fi", ignoreCase = true) == true ||
        htmlRes.errorReason?.contains("página web", ignoreCase = true) == true,
    )
    htmlFile.delete()

    val zipBytes = buildDeflatedTaskZipBytes("sub/model_hand.tflite")
    val nestedZipFile = File(context.cacheDir, "nested_deflated.task").apply {
      FileOutputStream(this).use { it.write(zipBytes) }
    }
    val zipRes = HandModelManager.validateMediaPipeTaskFile(nestedZipFile)
    assertTrue("ZipFile must validate nested DEFLATED tflite entries: ${zipRes.errorReason}", zipRes.valid)
    nestedZipFile.delete()
  }

  @Test
  fun `hand model manager accepts 2-byte NUL aligned MediaPipe task and rejects truncated or garbage-prefixed zip`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val alignedBytes = buildAlignedStoredTaskBytes()
    assertEquals(0.toByte(), alignedBytes[0])
    assertEquals(0.toByte(), alignedBytes[1])
    assertEquals('P'.code.toByte(), alignedBytes[2])
    assertEquals('K'.code.toByte(), alignedBytes[3])

    val alignedFile = File(context.cacheDir, "aligned_hand_landmarker.task").apply {
      writeBytes(alignedBytes)
    }
    try {
      val res = HandModelManager.validateMediaPipeTaskFile(alignedFile)
      assertTrue(
        "MediaPipe .task files starting with 0x00 0x00 PK must validate cleanly: ${res.errorReason}",
        res.valid,
      )
    } finally {
      alignedFile.delete()
    }

    val truncatedFile = File(context.cacheDir, "truncated_hand_landmarker.task").apply {
      writeBytes(alignedBytes.copyOf(alignedBytes.size - 32))
    }
    try {
      val res = HandModelManager.validateMediaPipeTaskFile(truncatedFile)
      assertFalse("Truncated .task missing EOCD must be rejected", res.valid)
    } finally {
      truncatedFile.delete()
    }

    val garbagePrefixed = alignedBytes.clone().apply {
      this[0] = 'X'.code.toByte()
      this[1] = 'Y'.code.toByte()
    }
    val garbageFile = File(context.cacheDir, "garbage_prefix.task").apply {
      writeBytes(garbagePrefixed)
    }
    try {
      val res = HandModelManager.validateMediaPipeTaskFile(garbageFile)
      assertFalse("Arbitrary non-NUL garbage before PK header must be rejected", res.valid)
    } finally {
      garbageFile.delete()
    }
  }

  @Test
  fun `hand model manager auto-downloads cleanly over mobile data as well as wifi`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    HandModelManager.deleteLocalModel(context)

    val zipBytes = buildAlignedStoredTaskBytes()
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
                "Content-Type: application/octet-stream\r\n" +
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
      val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
      cm.activeNetwork?.let { net ->
        val cellularMeteredCaps =
          ShadowNetworkCapabilities.newInstance().apply {
            shadowOf(this).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            shadowOf(this).removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
          }
        shadowOf(cm).setNetworkCapabilities(net, cellularMeteredCaps)
      }
      HandModelManager.modelUrlsOverride = listOf("http://127.0.0.1:${server.localPort}/hand_landmarker.task")
      HandModelManager.ensureAutoDownloadStarted(context)

      val deadline = System.currentTimeMillis() + 4000L
      while (HandModelManager.state.value !is HandModelState.Ready && System.currentTimeMillis() < deadline) {
        Thread.sleep(30L)
      }

      assertTrue(
        "Auto-download must complete on mobile data without waiting on Wi-Fi, got ${HandModelManager.state.value}",
        HandModelManager.state.value is HandModelState.Ready,
      )
      assertFalse((HandModelManager.state.value as HandModelState.Ready).isBundled)
    } finally {
      HandModelManager.modelUrlsOverride = null
      runCatching { server.close() }
      serverThread.join(1000L)
      HandModelManager.deleteLocalModel(context)
    }
  }

  @Test
  fun `excessive http redirects settle into Error and refreshState cleans orphan tmp`() =
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      HandModelManager.deleteLocalModel(context)

      val modelsDir = File(context.filesDir, "models").apply { mkdirs() }
      val orphanTmp = File(modelsDir, "hand_landmarker.task.999.dl.tmp").apply { writeText("stale") }
      assertTrue(orphanTmp.exists())

      HandModelManager.refreshState(context)
      assertFalse(
        "Orphaned .tmp file must be cleaned up when no transfer is active",
        orphanTmp.exists(),
      )

      val server = ServerSocket(0)
      val serverThread =
        thread(start = true) {
          runCatching {
            repeat(8) {
              server.accept().use { socket ->
                val reader = socket.getInputStream().bufferedReader()
                while (true) {
                  val line = reader.readLine() ?: break
                  if (line.isEmpty()) break
                }
                val resp =
                  "HTTP/1.1 302 Found\r\n" +
                    "Location: http://127.0.0.1:${server.localPort}/loop\r\n" +
                    "Content-Length: 0\r\n" +
                    "Connection: close\r\n\r\n"
                socket.getOutputStream().apply {
                  write(resp.toByteArray(Charsets.US_ASCII))
                  flush()
                }
              }
            }
          }
        }

      try {
        HandModelManager.modelUrlsOverride = listOf("http://127.0.0.1:${server.localPort}/start")
        HandModelManager.downloadOfficialModel(context, forceRestart = true)

        assertTrue(
          "Redirect loop (>5 hops) must transition cleanly to Error rather than staying in Downloading; got=${HandModelManager.state.value}",
          HandModelManager.state.value is HandModelState.Error,
        )
      } finally {
        HandModelManager.modelUrlsOverride = null
        runCatching { server.close() }
        serverThread.join(1000L)
        HandModelManager.deleteLocalModel(context)
      }
    }

  @Test
  fun `manifest obeys play permissions and omits WRITE_SETTINGS while keeping ACCESS_NETWORK_STATE`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val packageInfo =
      context.packageManager.getPackageInfo(
        context.packageName,
        PackageManager.GET_PERMISSIONS,
      )
    val permissions = packageInfo.requestedPermissions?.toList().orEmpty()
    assertTrue(Manifest.permission.CAMERA in permissions)
    assertTrue(Manifest.permission.INTERNET in permissions)
    assertTrue(Manifest.permission.ACCESS_NETWORK_STATE in permissions)
    assertFalse(Manifest.permission.WRITE_SETTINGS in permissions)
  }

  @Test
  fun `minimalist DetectorScreen keeps Camera free of selectors and organizes Controles Guia and Autorizacion tabs`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val app = context.applicationContext as Application
    shadowOf(app).grantPermissions(Manifest.permission.CAMERA)

    composeTestRule.setContent {
      GestoCamTheme(darkTheme = true) {
        DetectorScreen(
          uiState =
            MainUiState(
              isStateHydrated = true,
              isDetectorActive = false,
              isAccessibilityEnabled = true,
              handModelState = HandModelState.Ready("Descargado", 7_800_000L),
            ),
          isWideLayout = false,
          suppressAutoStart = true,
          onStartDetector = {},
          onStopDetector = {},
          onToggleSoftPause = {},
          onToggleBackground = {},
          onDownloadHandModel = {},
        )
      }
    }
    composeTestRule.waitForIdle()

    // Zero permission/mode selectors exist on the Camera screen
    composeTestRule.onNodeWithTag("setup_checklist_card").assertDoesNotExist()
    composeTestRule.onNodeWithTag("auth_permissions_card").assertDoesNotExist()
    composeTestRule.onNodeWithTag("wand_pointer_card").assertDoesNotExist()

    // Primary camera stage & floating dock are immediately visible without scroll
    composeTestRule.onNodeWithTag("toggle_detector_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("floating_screen_dock").assertIsDisplayed()

    // Tap Controles dock tab -> overlapping sheet opens with mode selectors & background switch
    composeTestRule.onNodeWithTag("nav_tab_controls").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("background_service_switch").assertIsDisplayed()
    composeTestRule.onNodeWithTag("wand_pointer_card").assertIsDisplayed()

    // Tap Guía dock tab -> overlapping sheet transitions to gestures, pointer guide, and modes
    composeTestRule.onNodeWithTag("nav_tab_guide").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("gesture_guide_card").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("gesture_guide_row_swipe_right").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText("Pasar página").assertIsDisplayed()
    composeTestRule.onNodeWithTag("gesture_guide_row_swipe_left").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText("Ir atrás").assertIsDisplayed()
    composeTestRule.onNodeWithTag("gesture_guide_row_peace_v").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText("Menú principal").assertIsDisplayed()
    composeTestRule.onNodeWithTag("gesture_guide_row_three_fingers").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText("Galería de apps abiertas").assertIsDisplayed()
    composeTestRule.onNodeWithTag("gesture_guide_row_fist_grab").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText("Pausar / Reanudar vídeo").assertIsDisplayed()
    composeTestRule.onNodeWithTag("wand_guide_card").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("modes_guide_card").performScrollTo().assertIsDisplayed()

    // Tap Autorización dock tab -> permission & model rows are displayed
    composeTestRule.onNodeWithTag("nav_tab_auth").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("auth_permissions_card").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("auth_camera_row").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("auth_accessibility_row").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("auth_notifications_row").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("auth_model_row").performScrollTo().assertIsDisplayed()

    // Zero old modes, tech toggle, or sandbox UI exist
    composeTestRule.onNodeWithTag("hud_tech_toggle_button").assertDoesNotExist()
    composeTestRule.onNodeWithTag("mode_category_pointer").assertDoesNotExist()
    composeTestRule.onNodeWithTag("mode_category_analog").assertDoesNotExist()
    composeTestRule.onNodeWithTag("sandbox_toggle_header").assertDoesNotExist()
    composeTestRule.onNodeWithText("Ratón").assertDoesNotExist()
    composeTestRule.onNodeWithText("Ajustes").assertDoesNotExist()
  }

  @Test
  fun `minimalist DetectorScreen keeps Camera free of setup selectors and shows accessibility and cancel CTAs in Autorizacion`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val app = context.applicationContext as Application
    shadowOf(app).grantPermissions(Manifest.permission.CAMERA)

    var cancelled = false
    composeTestRule.setContent {
      GestoCamTheme(darkTheme = true) {
        DetectorScreen(
          uiState =
            MainUiState(
              isStateHydrated = true,
              isDetectorActive = false,
              isAccessibilityEnabled = false,
              handModelState = HandModelState.Downloading(0.45f),
            ),
          isWideLayout = false,
          suppressAutoStart = true,
          onStartDetector = {},
          onStopDetector = {},
          onToggleSoftPause = {},
          onToggleBackground = {},
          onDownloadHandModel = {},
          onCancelDownloadHandModel = { cancelled = true },
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("setup_accessibility_button").assertDoesNotExist()
    composeTestRule.onNodeWithTag("nav_tab_auth").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("auth_permissions_card").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("setup_accessibility_button").performScrollTo().assertIsDisplayed()
    composeTestRule
      .onNodeWithTag("cancel_download_21p_button")
      .performScrollTo()
      .assertIsDisplayed()
      .performClick()
    assertTrue(cancelled)
  }

  @Test
  fun `hand model manager rejects insecure non-HTTPS URLs in production and decompression bomb zip entries`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    assertTrue(
      HandModelManager.isAllowedDownloadUrl(
        java.net.URL("https://storage.googleapis.com/mediapipe-models/hand_landmarker.task"),
        allowInsecureLoopback = false,
      )
    )
    assertFalse(
      HandModelManager.isAllowedDownloadUrl(
        java.net.URL("http://storage.googleapis.com/mediapipe-models/hand_landmarker.task"),
        allowInsecureLoopback = false,
      )
    )
    assertFalse(
      HandModelManager.isAllowedDownloadUrl(
        java.net.URL("http://127.0.0.1:8080/hand_landmarker.task"),
        allowInsecureLoopback = false,
      )
    )
    assertTrue(
      HandModelManager.isAllowedDownloadUrl(
        java.net.URL("http://127.0.0.1:8080/hand_landmarker.task"),
        allowInsecureLoopback = true,
      )
    )

    // Compressed ~65KB zip whose uncompressed .tflite payload exceeds MAX_MODEL_BYTES (64 MB)
    val bombFile = File(context.cacheDir, "zip_bomb_model.task")
    try {
      ZipOutputStream(FileOutputStream(bombFile)).use { zos ->
        zos.setLevel(Deflater.BEST_COMPRESSION)
        zos.putNextEntry(ZipEntry("oversized.tflite"))
        val header = ByteArray(1024 * 1024)
        header[4] = 'T'.code.toByte()
        header[5] = 'F'.code.toByte()
        header[6] = 'L'.code.toByte()
        header[7] = '3'.code.toByte()
        repeat(66) { zos.write(header) }
        zos.closeEntry()
      }
      assertTrue(bombFile.length() < 1_000_000L)
      val validation = HandModelManager.validateMediaPipeTaskFile(bombFile)
      assertFalse("Oversized decompressed zip entry (>64 MB) must be rejected", validation.valid)
    } finally {
      bombFile.delete()
    }
  }

}
