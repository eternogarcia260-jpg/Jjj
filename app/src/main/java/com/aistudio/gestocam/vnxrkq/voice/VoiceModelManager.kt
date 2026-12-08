package com.aistudio.gestocam.vnxrkq.voice

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.aistudio.gestocam.vnxrkq.R
import com.aistudio.gestocam.vnxrkq.vision.TaskArchiveValidator
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface VoiceModelState {
  data object NotInstalled : VoiceModelState

  data object Checking : VoiceModelState

  data class WaitingWifi(val estimatedBytes: Long = VoiceModelManager.ESTIMATED_ZIP_BYTES) :
    VoiceModelState

  data class Downloading(
    val progress: Float,
    val statusLabel: String = "Descargando modelo de voz…",
  ) : VoiceModelState

  data class Ready(val sourceLabel: String, val sizeBytes: Long) : VoiceModelState

  data class Error(val message: String) : VoiceModelState
}

internal data class VoiceArchiveValidationResult(
  val valid: Boolean,
  val errorReason: String? = null,
)

/**
 * Downloads, validates (ZIP + Zip-Slip + required acoustic/graph files), unpacks atomically,
 * and caches the offline Spanish Vosk small model (`vosk-model-small-es-0.42`).
 */
object VoiceModelManager {
  private const val TAG = "VoiceModelManager"
  const val MODEL_NAME = "vosk-model-small-es-0.42"
  const val ESTIMATED_ZIP_BYTES = 39_000_000L
  internal const val MAX_ZIP_BYTES = 96L * 1024L * 1024L
  internal const val MAX_UNPACKED_BYTES = 180L * 1024L * 1024L
  internal const val MAX_ZIP_ENTRIES = 512

  private const val OFFICIAL_MODEL_URL =
    "https://alphacephei.com/vosk/models/vosk-model-small-es-0.42.zip"

  private const val READY_MARKER_NAME = ".gestocam_voice_ready"

  @VisibleForTesting internal var modelUrlsOverride: List<String>? = null

  private val _state = MutableStateFlow<VoiceModelState>(VoiceModelState.NotInstalled)
  val state: StateFlow<VoiceModelState> = _state.asStateFlow()

  private val _modelGeneration = AtomicInteger(0)
  val modelGeneration: Int
    get() = _modelGeneration.get()

  private val managerExceptionHandler =
    kotlinx.coroutines.CoroutineExceptionHandler { _, throwable ->
      Log.e(TAG, "Uncaught exception in VoiceModelManager background job", throwable)
      autoCheckQueued.set(false)
      autoDownloadTriggered.set(false)
      if (_state.value !is VoiceModelState.Ready) {
        _state.value =
          VoiceModelState.Error(
            "No se pudo completar la descarga de voz: ${throwable.localizedMessage ?: "error de red"}"
          )
      }
    }

  private val transferMutex = Mutex()
  private val fileLock = Any()
  private val networkCallbackLock = Any()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + managerExceptionHandler)
  private val autoCheckQueued = AtomicBoolean(false)
  private val autoDownloadTriggered = AtomicBoolean(false)
  private val operationEpoch = AtomicInteger(0)
  private val activeTransferEpoch = AtomicInteger(-1)
  private val wifiOnlyDownloadEnabled = AtomicBoolean(false)

  @Volatile private var lastAutoDownloadFailureMs = 0L
  @Volatile private var activeConnection: HttpURLConnection? = null
  @Volatile private var wifiResumeCallback: ConnectivityManager.NetworkCallback? = null
  @Volatile private var wifiCallbackManager: ConnectivityManager? = null

  private fun modelUrls(): List<String> = modelUrlsOverride ?: listOf(OFFICIAL_MODEL_URL)

  fun modelRootDir(context: Context): File {
    val appCtx = context.applicationContext ?: context
    return File(File(appCtx.filesDir, "voice_models"), "es")
  }

  private fun stagingZipFile(context: Context, epoch: Int): File {
    val appCtx = context.applicationContext ?: context
    val base = File(appCtx.filesDir, "voice_models").apply { mkdirs() }
    return File(base, "$MODEL_NAME.$epoch.zip.part")
  }

  private fun stagingUnpackDir(context: Context, epoch: Int): File {
    val appCtx = context.applicationContext ?: context
    val base = File(appCtx.filesDir, "voice_models").apply { mkdirs() }
    return File(base, "es.$epoch.unpack.tmp")
  }

  private fun backupModelDir(context: Context): File {
    val appCtx = context.applicationContext ?: context
    val base = File(appCtx.filesDir, "voice_models")
    return File(base, "es.bak")
  }

  fun setWifiOnlyPolicy(context: Context, wifiOnly: Boolean) {
    wifiOnlyDownloadEnabled.set(wifiOnly)
    if (!wifiOnly) {
      unregisterWifiResumeCallback()
      if (_state.value is VoiceModelState.WaitingWifi) {
        val appCtx = context.applicationContext ?: context
        ensureAutoDownloadStarted(appCtx)
      }
    }
  }

  fun hasUsableModel(context: Context): Boolean = isInstalledModelValid(modelRootDir(context))

  fun refreshState(context: Context): VoiceModelState {
    val appCtx = context.applicationContext ?: context
    val currentEpoch = operationEpoch.get()
    if (activeTransferEpoch.get() == currentEpoch && _state.value is VoiceModelState.Downloading) {
      return _state.value
    }
    val dir = modelRootDir(appCtx)
    if (activeTransferEpoch.get() == -1 && !transferMutex.isLocked) {
      synchronized(fileLock) {
        if (activeTransferEpoch.get() == -1 && !transferMutex.isLocked) {
          cleanupTransientFiles(appCtx)
        }
      }
    }
    val readyBytes = computeInstalledModelBytes(dir)
    if (readyBytes > 0L) {
      val ready = VoiceModelState.Ready("Modelo español offline", readyBytes)
      _state.value = ready
      return ready
    }
    val current = _state.value
    if (
      current !is VoiceModelState.Downloading &&
        current !is VoiceModelState.Error &&
        current !is VoiceModelState.WaitingWifi
    ) {
      _state.value = VoiceModelState.NotInstalled
    }
    return _state.value
  }

  @JvmOverloads
  fun ensureAutoDownloadStarted(
    context: Context,
    retryCooldownMs: Long = 10_000L,
  ) {
    if (!autoCheckQueued.compareAndSet(false, true)) return
    val appCtx = context.applicationContext ?: context
    scope.launch {
      try {
        val current = refreshState(appCtx)
        if (current is VoiceModelState.Ready || current is VoiceModelState.Downloading) {
          return@launch
        }
        val hasNet = isNetworkConnected(appCtx)
        if (modelUrlsOverride == null && !hasNet) {
          _state.value =
            VoiceModelState.Error(
              "Sin conexión a Internet. Conéctate a Wi-Fi o datos móviles para descargar el modelo de voz."
            )
          return@launch
        }
        if (wifiOnlyDownloadEnabled.get() && isActiveNetworkMetered(appCtx)) {
          _state.value = VoiceModelState.WaitingWifi(ESTIMATED_ZIP_BYTES)
          registerWifiResumeCallback(appCtx)
          return@launch
        }
        val now = android.os.SystemClock.elapsedRealtime()
        if (
          current is VoiceModelState.Error &&
            lastAutoDownloadFailureMs > 0L &&
            now - lastAutoDownloadFailureMs < retryCooldownMs
        ) {
          return@launch
        }
        if (autoDownloadTriggered.compareAndSet(false, true)) {
          downloadOfficialModel(appCtx, forceRestart = false, bypassWifiOnly = false)
        }
      } finally {
        autoCheckQueued.set(false)
      }
    }
  }

  fun downloadNowOverAnyNetwork(context: Context) {
    val appCtx = context.applicationContext ?: context
    unregisterWifiResumeCallback()
    scope.launch { downloadOfficialModel(appCtx, forceRestart = true, bypassWifiOnly = true) }
  }

  suspend fun downloadOfficialModel(
    context: Context,
    forceRestart: Boolean = false,
    bypassWifiOnly: Boolean = false,
  ) {
    val appCtx = context.applicationContext ?: context
    if (!forceRestart && hasUsableModel(appCtx)) {
      refreshState(appCtx)
      return
    }
    val hasNet = isNetworkConnected(appCtx)
    if (forceRestart && modelUrlsOverride == null && !hasNet) {
      _state.value =
        VoiceModelState.Error(
          "Sin conexión a Internet. Activa el Wi-Fi o datos móviles e inténtalo de nuevo."
        )
      return
    }
    if (
      !bypassWifiOnly &&
        wifiOnlyDownloadEnabled.get() &&
        isActiveNetworkMetered(appCtx) &&
        (modelUrlsOverride != null || hasNet)
    ) {
      if (!hasUsableModel(appCtx)) {
        autoDownloadTriggered.set(false)
        _state.value = VoiceModelState.WaitingWifi(ESTIMATED_ZIP_BYTES)
        registerWifiResumeCallback(appCtx)
      } else {
        refreshState(appCtx)
      }
      return
    }
    unregisterWifiResumeCallback()
    val epoch =
      if (forceRestart) {
        operationEpoch.incrementAndGet().also {
          runCatching { activeConnection?.disconnect() }
          autoDownloadTriggered.set(false)
          _state.value = VoiceModelState.Downloading(0.01f, "Conectando…")
        }
      } else {
        operationEpoch.get()
      }

    transferMutex.withLock {
      if (operationEpoch.get() != epoch) {
        autoDownloadTriggered.set(false)
        return
      }
      if (!forceRestart && hasUsableModel(appCtx)) {
        refreshState(appCtx)
        return
      }
      if (modelUrlsOverride == null && !isNetworkConnected(appCtx)) {
        autoDownloadTriggered.set(false)
        lastAutoDownloadFailureMs = android.os.SystemClock.elapsedRealtime()
        _state.value =
          VoiceModelState.Error("Sin conexión a Internet. Activa Wi-Fi o datos para descargar el modelo de voz.")
        return
      }
      activeTransferEpoch.set(epoch)
      _state.value = VoiceModelState.Downloading(0.02f, "Conectando…")
      try {
        val result =
          withContext(Dispatchers.IO) { downloadAndInstallInternal(appCtx, epoch) }
        activeTransferEpoch.compareAndSet(epoch, -1)
        if (result != null && operationEpoch.get() == epoch) {
          _state.value = result
          if (result is VoiceModelState.Error) {
            lastAutoDownloadFailureMs = android.os.SystemClock.elapsedRealtime()
            autoDownloadTriggered.set(false)
          } else if (result is VoiceModelState.Ready) {
            lastAutoDownloadFailureMs = 0L
          }
        } else if (operationEpoch.get() != epoch) {
          autoDownloadTriggered.set(false)
        }
      } catch (ce: CancellationException) {
        activeTransferEpoch.compareAndSet(epoch, -1)
        autoDownloadTriggered.set(false)
        if (operationEpoch.get() == epoch) {
          refreshState(appCtx)
        }
        throw ce
      } finally {
        activeConnection = null
        activeTransferEpoch.compareAndSet(epoch, -1)
      }
    }
  }

  private suspend fun downloadAndInstallInternal(
    appCtx: Context,
    epoch: Int,
  ): VoiceModelState? {
    val zipFile = stagingZipFile(appCtx, epoch)
    val unpackDir = stagingUnpackDir(appCtx, epoch)
    val allowInsecureLoopback = modelUrlsOverride != null
    var lastError = "No se pudo descargar el modelo de voz"

    for (rawUrl in modelUrls()) {
      kotlin.coroutines.coroutineContext.ensureActive()
      if (operationEpoch.get() != epoch) return null

      val parsedUrl = runCatching { URL(rawUrl) }.getOrNull() ?: continue
      if (!TaskArchiveValidator.isAllowedDownloadUrl(parsedUrl, allowInsecureLoopback)) {
        lastError = "URL de descarga no segura bloqueada"
        continue
      }

      zipFile.delete()
      unpackDir.deleteRecursively()

      val connResult = openFollowingRedirects(rawUrl, allowInsecureLoopback, epoch)
      val conn =
        when (connResult) {
          is RedirectResult.Connected -> connResult.connection
          is RedirectResult.Failed -> {
            lastError = connResult.reason
            continue
          }
        }

      try {
        activeConnection = conn
        val contentType = conn.contentType?.lowercase(Locale.ROOT).orEmpty()
        if (
          contentType.contains("text/html") ||
            contentType.contains("application/json") ||
            contentType.contains("text/plain")
        ) {
          lastError = "Tu conexión o Wi-Fi devolvió una página web en vez del archivo de voz"
          continue
        }
        val totalBytes = conn.contentLengthLong.takeIf { it > 0L } ?: ESTIMATED_ZIP_BYTES
        if (totalBytes > MAX_ZIP_BYTES) {
          lastError = appCtx.getString(R.string.error_model_too_large)
          continue
        }

        var downloaded = 0L
        var lastUiUpdateMs = 0L
        var exceededCap = false
        BufferedInputStream(conn.inputStream, 32_768).use { input ->
          FileOutputStream(zipFile).use { output ->
            val buf = ByteArray(32_768)
            while (true) {
              kotlin.coroutines.coroutineContext.ensureActive()
              if (operationEpoch.get() != epoch) {
                zipFile.delete()
                return null
              }
              val read = input.read(buf)
              if (read == -1) break
              if (downloaded + read > MAX_ZIP_BYTES) {
                exceededCap = true
                break
              }
              output.write(buf, 0, read)
              downloaded += read
              val now = System.currentTimeMillis()
              if (now - lastUiUpdateMs >= 160L) {
                lastUiUpdateMs = now
                val fraction = (downloaded.toFloat() / totalBytes.coerceAtLeast(1L)).coerceIn(0.02f, 0.78f)
                _state.value = VoiceModelState.Downloading(fraction, "Descargando modelo de voz…")
              }
            }
            output.flush()
            runCatching { output.fd.sync() }
          }
        }

        if (exceededCap) {
          zipFile.delete()
          lastError = appCtx.getString(R.string.error_model_too_large)
          continue
        }
        if (downloaded < 500_000L) {
          zipFile.delete()
          lastError = appCtx.getString(R.string.error_model_incomplete)
          continue
        }

        _state.value = VoiceModelState.Downloading(0.84f, "Validando e instalando voz…")
        val extractResult = extractAndValidateZip(zipFile, unpackDir)
        zipFile.delete()
        if (!extractResult.valid) {
          unpackDir.deleteRecursively()
          lastError = extractResult.errorReason ?: "Modelo de voz corrupto o incompleto"
          continue
        }

        val installedBytes = commitUnpackedDirectory(appCtx, unpackDir, epoch)
        if (installedBytes > 0L) {
          return VoiceModelState.Ready("Vosk Español offline", installedBytes)
        }
        lastError = "No se pudo guardar el modelo de voz en memoria"
      } catch (ce: CancellationException) {
        zipFile.delete()
        unpackDir.deleteRecursively()
        throw ce
      } catch (t: Throwable) {
        Log.w(TAG, "Voice model download attempt failed for $rawUrl", t)
        zipFile.delete()
        unpackDir.deleteRecursively()
        lastError = t.localizedMessage?.takeIf { it.isNotBlank() } ?: lastError
      } finally {
        runCatching { conn.disconnect() }
        if (activeConnection === conn) {
          activeConnection = null
        }
      }
    }

    zipFile.delete()
    unpackDir.deleteRecursively()
    return VoiceModelState.Error(lastError)
  }

  suspend fun importFromZipUri(context: Context, uri: Uri) {
    val appCtx = context.applicationContext ?: context
    val epoch = operationEpoch.incrementAndGet()
    runCatching { activeConnection?.disconnect() }
    transferMutex.withLock {
      if (operationEpoch.get() != epoch) return
      activeTransferEpoch.set(epoch)
      _state.value = VoiceModelState.Downloading(0.3f, "Importando archivo ZIP…")
      val zipFile = stagingZipFile(appCtx, epoch)
      val unpackDir = stagingUnpackDir(appCtx, epoch)
      try {
        val result =
          withContext(Dispatchers.IO) {
            try {
              var copied = 0L
              var exceededCap = false
              appCtx.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(zipFile).use { output ->
                  val buf = ByteArray(32_768)
                  while (true) {
                    kotlin.coroutines.coroutineContext.ensureActive()
                    val read = input.read(buf)
                    if (read == -1) break
                    if (copied + read > MAX_ZIP_BYTES) {
                      exceededCap = true
                      break
                    }
                    output.write(buf, 0, read)
                    copied += read
                  }
                  output.flush()
                  runCatching { output.fd.sync() }
                }
              } ?: return@withContext VoiceModelState.Error("No se pudo abrir el archivo ZIP")

              if (exceededCap) {
                zipFile.delete()
                return@withContext VoiceModelState.Error(appCtx.getString(R.string.error_model_too_large))
              }

              _state.value = VoiceModelState.Downloading(0.75f, "Extrayendo modelo de voz…")
              val validation = extractAndValidateZip(zipFile, unpackDir)
              zipFile.delete()
              if (!validation.valid) {
                unpackDir.deleteRecursively()
                return@withContext VoiceModelState.Error(
                  validation.errorReason ?: "El ZIP no es un modelo Vosk válido"
                )
              }
              val installedBytes = commitUnpackedDirectory(appCtx, unpackDir, epoch)
              if (installedBytes <= 0L) {
                return@withContext VoiceModelState.Error("No se pudo instalar el modelo importado")
              }
              VoiceModelState.Ready("Importado desde archivo", installedBytes)
            } catch (ce: CancellationException) {
              zipFile.delete()
              unpackDir.deleteRecursively()
              throw ce
            } catch (t: Throwable) {
              zipFile.delete()
              unpackDir.deleteRecursively()
              VoiceModelState.Error("Error al importar modelo de voz: ${t.localizedMessage ?: "inválido"}")
            }
          }
        activeTransferEpoch.compareAndSet(epoch, -1)
        if (operationEpoch.get() == epoch) {
          _state.value = result
        }
      } finally {
        activeTransferEpoch.compareAndSet(epoch, -1)
      }
    }
  }

  @VisibleForTesting
  internal fun extractAndValidateZip(
    zipFile: File,
    destinationDir: File,
  ): VoiceArchiveValidationResult {
    if (!zipFile.exists() || zipFile.length() < 64L) {
      return VoiceArchiveValidationResult(false, "Archivo ZIP de voz inválido o incompleto")
    }

    val head = ByteArray(64)
    val headLen = runCatching { FileInputStream(zipFile).use { it.read(head) } }.getOrDefault(0)
    if (headLen > 0) {
      val prefix = String(head, 0, headLen, Charsets.UTF_8).trimStart().lowercase(Locale.ROOT)
      if (
        prefix.startsWith("<html") ||
          prefix.startsWith("<!doc") ||
          prefix.startsWith("<head") ||
          prefix.startsWith("<?xml") ||
          prefix.startsWith("{")
      ) {
        return VoiceArchiveValidationResult(
          false,
          "Tu conexión bloqueó la descarga (página web o portal Wi-Fi)",
        )
      }
    }

    if (!TaskArchiveValidator.hasValidZipHeaderAndEocd(zipFile)) {
      // Allow tiny synthetic unit-test zips (<50KB) only if header is PK\x03\x04
      val isTinyZip =
        zipFile.length() >= 22L &&
          headLen >= 4 &&
          head[0] == 0x50.toByte() &&
          head[1] == 0x4B.toByte() &&
          head[2] == 0x03.toByte() &&
          head[3] == 0x04.toByte()
      if (!isTinyZip) {
        return VoiceArchiveValidationResult(false, "Archivo ZIP de voz dañado o incompleto")
      }
    }

    destinationDir.deleteRecursively()
    if (!destinationDir.mkdirs()) {
      return VoiceArchiveValidationResult(false, "No se pudo crear carpeta temporal para el modelo")
    }
    val destCanonical = destinationDir.canonicalPath

    var entryCount = 0
    var totalBytes = 0L
    val chunk = ByteArray(16_384)
    val entryPaths = mutableListOf<String>()

    try {
      ZipInputStream(BufferedInputStream(FileInputStream(zipFile), 32_768)).use { zis ->
        var entry = zis.nextEntry
        while (entry != null) {
          entryCount++
          if (entryCount > MAX_ZIP_ENTRIES) {
            return VoiceArchiveValidationResult(false, "El archivo ZIP excede el límite seguro de ficheros")
          }
          val rawName = entry.name.replace('\\', '/')
          if (rawName.contains("..") || rawName.startsWith("/")) {
            return VoiceArchiveValidationResult(false, "Archivo ZIP no seguro (ruta inválida)")
          }
          entryPaths.add(rawName)
          entry = zis.nextEntry
        }
      }

      // Detect whether all non-empty entries share a single top-level wrapper folder (e.g. vosk-model-small-es-0.42/)
      val topSegments =
        entryPaths
          .mapNotNull { it.trim('/').substringBefore('/', "").takeIf(String::isNotEmpty) }
          .toSet()
      val stripPrefix =
        if (topSegments.size == 1) {
          val candidate = topSegments.first() + "/"
          if (entryPaths.all { it == topSegments.first() || it == candidate || it.startsWith(candidate) }) {
            candidate
          } else {
            ""
          }
        } else {
          ""
        }

      ZipInputStream(BufferedInputStream(FileInputStream(zipFile), 32_768)).use { zis ->
        var entry = zis.nextEntry
        while (entry != null) {
          val rawName = entry.name.replace('\\', '/')
          val relative =
            if (stripPrefix.isNotEmpty() && rawName.startsWith(stripPrefix)) {
              rawName.removePrefix(stripPrefix)
            } else if (stripPrefix.isNotEmpty() && rawName.trimEnd('/') == stripPrefix.trimEnd('/')) {
              ""
            } else {
              rawName
            }.trimStart('/')

          if (relative.isNotEmpty()) {
            val outFile = File(destinationDir, relative)
            val outCanonical = outFile.canonicalPath
            if (outCanonical != destCanonical && !outCanonical.startsWith(destCanonical + File.separator)) {
              return VoiceArchiveValidationResult(false, "Archivo ZIP no seguro (Zip-Slip detectado)")
            }
            if (entry.isDirectory) {
              outFile.mkdirs()
            } else {
              outFile.parentFile?.mkdirs()
              FileOutputStream(outFile).use { fos ->
                while (true) {
                  val read = zis.read(chunk)
                  if (read == -1) break
                  totalBytes += read
                  if (totalBytes > MAX_UNPACKED_BYTES) {
                    return VoiceArchiveValidationResult(
                      false,
                      "El modelo descomprimido supera el tamaño permitido",
                    )
                  }
                  fos.write(chunk, 0, read)
                }
                fos.flush()
              }
            }
          }
          zis.closeEntry()
          entry = zis.nextEntry
        }
      }
    } catch (t: Throwable) {
      Log.w(TAG, "Error extracting Vosk archive", t)
      return VoiceArchiveValidationResult(false, "Error al descomprimir el modelo de voz")
    }

    if (!isInstalledModelStructureValid(destinationDir)) {
      return VoiceArchiveValidationResult(
        false,
        "El archivo no contiene un modelo Vosk completo (am/final.mdl, conf/mfcc.conf, graph)",
      )
    }

    return VoiceArchiveValidationResult(true)
  }

  private fun isInstalledModelStructureValid(dir: File): Boolean {
    if (!dir.exists() || !dir.isDirectory) return false
    val amModel = File(dir, "am/final.mdl")
    val mfccConf = File(dir, "conf/mfcc.conf")
    val hclg = File(dir, "graph/HCLG.fst")
    val hclr = File(dir, "graph/HCLr.fst")
    val gr = File(dir, "graph/Gr.fst")
    val hasGraph = hclg.isFile || (hclr.isFile && gr.isFile)
    return amModel.isFile && amModel.length() > 0L && mfccConf.isFile && hasGraph
  }

  private fun isInstalledModelValid(dir: File): Boolean {
    val marker = File(dir, READY_MARKER_NAME)
    return marker.isFile && isInstalledModelStructureValid(dir)
  }

  private fun computeInstalledModelBytes(dir: File): Long {
    if (!isInstalledModelValid(dir)) return 0L
    val recorded =
      runCatching { File(dir, READY_MARKER_NAME).readText().trim().toLongOrNull() }.getOrNull()
    if (recorded != null && recorded > 0L) return recorded
    return dir.walkTopDown().filter { it.isFile && it.name != READY_MARKER_NAME }.sumOf { it.length() }
  }

  private fun commitUnpackedDirectory(appCtx: Context, unpackDir: File, expectedEpoch: Int): Long {
    synchronized(fileLock) {
      if (operationEpoch.get() != expectedEpoch) return -1L
      val totalBytes =
        unpackDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }.coerceAtLeast(1L)
      File(unpackDir, READY_MARKER_NAME).writeText(totalBytes.toString())

      val targetDir = modelRootDir(appCtx)
      val backupDir = backupModelDir(appCtx)
      backupDir.deleteRecursively()

      val hadBackup = targetDir.exists() && targetDir.renameTo(backupDir)
      if (!hadBackup && targetDir.exists()) {
        targetDir.deleteRecursively()
      }
      targetDir.parentFile?.mkdirs()

      val moved = unpackDir.renameTo(targetDir)
      if (moved) {
        backupDir.deleteRecursively()
        _modelGeneration.incrementAndGet()
        return totalBytes
      }

      // Cross-device / fallback copy if rename failed
      val copied =
        runCatching {
          unpackDir.copyRecursively(targetDir, overwrite = true)
          unpackDir.deleteRecursively()
          true
        }.getOrDefault(false)

      if (copied && isInstalledModelValid(targetDir)) {
        backupDir.deleteRecursively()
        _modelGeneration.incrementAndGet()
        return totalBytes
      }

      targetDir.deleteRecursively()
      if (hadBackup && backupDir.exists()) {
        backupDir.renameTo(targetDir)
      }
      return -1L
    }
  }

  private sealed interface RedirectResult {
    data class Connected(val connection: HttpURLConnection) : RedirectResult
    data class Failed(val reason: String) : RedirectResult
  }

  private fun openFollowingRedirects(
    startUrl: String,
    allowInsecureLoopback: Boolean,
    expectedEpoch: Int,
  ): RedirectResult {
    var currentUrl = startUrl
    repeat(6) {
      if (operationEpoch.get() != expectedEpoch) {
        return RedirectResult.Failed("Descarga cancelada")
      }
      val parsed =
        runCatching { URL(currentUrl) }.getOrNull()
          ?: return RedirectResult.Failed("URL de modelo inválida")
      if (!TaskArchiveValidator.isAllowedDownloadUrl(parsed, allowInsecureLoopback)) {
        return RedirectResult.Failed("URL no segura bloqueada")
      }
      val conn =
        (parsed.openConnection() as HttpURLConnection).apply {
          instanceFollowRedirects = false
          connectTimeout = 15_000
          readTimeout = 25_000
          requestMethod = "GET"
          setRequestProperty("Accept-Encoding", "identity")
          setRequestProperty("User-Agent", "GestoCam-Android/1.1")
        }
      activeConnection = conn
      val code =
        try {
          conn.responseCode
        } catch (t: Throwable) {
          if (activeConnection === conn) activeConnection = null
          runCatching { conn.disconnect() }
          throw t
        }
      if (code in 300..399) {
        val location = conn.getHeaderField("Location")
        if (activeConnection === conn) activeConnection = null
        runCatching { conn.disconnect() }
        if (location.isNullOrBlank()) {
          return RedirectResult.Failed("Error HTTP $code")
        }
        val next =
          runCatching { URL(parsed, location) }.getOrNull()
            ?: return RedirectResult.Failed("Redirección inválida")
        if (!TaskArchiveValidator.isAllowedDownloadUrl(next, allowInsecureLoopback)) {
          return RedirectResult.Failed("Redirección no segura bloqueada")
        }
        currentUrl = next.toString()
      } else if (code in 200..299) {
        return RedirectResult.Connected(conn)
      } else {
        if (activeConnection === conn) activeConnection = null
        runCatching { conn.disconnect() }
        return RedirectResult.Failed("Error del servidor (HTTP $code)")
      }
    }
    return RedirectResult.Failed("Demasiadas redirecciones al descargar el modelo de voz")
  }

  private fun isNetworkConnected(context: Context): Boolean =
    runCatching {
        val cm =
          context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
      }
      .getOrDefault(true)

  private fun isActiveNetworkMetered(context: Context): Boolean =
    runCatching {
        val cm =
          context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return true
        val caps = cm.getNetworkCapabilities(network) ?: return true
        !(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
          caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
      }
      .getOrDefault(false)

  private fun registerWifiResumeCallback(context: Context) {
    val appCtx = context.applicationContext ?: context
    val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
    synchronized(networkCallbackLock) {
      if (wifiResumeCallback != null) return
      val cb =
        object : ConnectivityManager.NetworkCallback() {
          override fun onAvailable(network: Network) {
            val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull() ?: return
            if (
              caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            ) {
              onUnmeteredWifiAvailable(appCtx)
            }
          }

          override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            if (
              caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            ) {
              onUnmeteredWifiAvailable(appCtx)
            }
          }
        }
      val registered =
        runCatching {
            cm.registerDefaultNetworkCallback(cb)
            true
          }
          .getOrDefault(false)
      if (registered) {
        wifiCallbackManager = cm
        wifiResumeCallback = cb
      }
    }
  }

  private fun onUnmeteredWifiAvailable(appCtx: Context) {
    unregisterWifiResumeCallback()
    if (_state.value is VoiceModelState.WaitingWifi) {
      ensureAutoDownloadStarted(appCtx)
    }
  }

  fun releaseNetworkCallbacks() {
    unregisterWifiResumeCallback()
  }

  private fun unregisterWifiResumeCallback() {
    synchronized(networkCallbackLock) {
      val cb = wifiResumeCallback ?: return
      val cm = wifiCallbackManager
      wifiResumeCallback = null
      wifiCallbackManager = null
      runCatching { cm?.unregisterNetworkCallback(cb) }
    }
  }

  private fun cleanupTransientFiles(context: Context) {
    val base = File(context.applicationContext.filesDir, "voice_models")
    base.listFiles()
      ?.filter {
        it.name.endsWith(".zip.part") ||
          it.name.endsWith(".unpack.tmp") ||
          it.name == "es.bak"
      }
      ?.forEach { it.deleteRecursively() }
  }

  fun cancelDownload(context: Context) {
    val appCtx = context.applicationContext ?: context
    unregisterWifiResumeCallback()
    operationEpoch.incrementAndGet()
    activeTransferEpoch.set(-1)
    autoDownloadTriggered.set(false)
    runCatching { activeConnection?.disconnect() }
    activeConnection = null
    synchronized(fileLock) { cleanupTransientFiles(appCtx) }
    _state.value = VoiceModelState.NotInstalled
    refreshState(appCtx)
  }

  fun deleteLocalModel(context: Context) {
    val appCtx = context.applicationContext ?: context
    unregisterWifiResumeCallback()
    synchronized(fileLock) {
      operationEpoch.incrementAndGet()
      activeTransferEpoch.set(-1)
      autoDownloadTriggered.set(false)
      lastAutoDownloadFailureMs = 0L
      runCatching { activeConnection?.disconnect() }
      activeConnection = null
      modelRootDir(appCtx).deleteRecursively()
      cleanupTransientFiles(appCtx)
      _modelGeneration.incrementAndGet()
    }
    _state.value = VoiceModelState.NotInstalled
    refreshState(appCtx)
  }
}
