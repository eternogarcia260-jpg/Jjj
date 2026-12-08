package com.aistudio.gestocam.vnxrkq.vision

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.aistudio.gestocam.vnxrkq.R
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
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

sealed interface HandModelState {
  data object NotInstalled : HandModelState
  data object WaitingWifi : HandModelState
  data class Downloading(val progress: Float) : HandModelState
  data class Ready(
    val sourceLabel: String,
    val sizeBytes: Long,
    val isBundled: Boolean = false,
  ) : HandModelState
  data class Error(val message: String) : HandModelState
}

/**
 * Manages the MediaPipe `hand_landmarker.task` neural bundle:
 * automatically downloads from official Google Storage on unmetered Wi-Fi into app-private storage,
 * supports pre-bundled APK assets, and preserves Storage Access Framework (.task) import.
 */
object HandModelManager {
  private const val TAG = "HandModelManager"
  private const val ASSET_NAME = "hand_landmarker.task"
  const val MAX_MODEL_BYTES = 64L * 1024L * 1024L
  private val OFFICIAL_MODEL_URLS =
    listOf(
      "https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task",
      "https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/latest/hand_landmarker.task",
    )

  @VisibleForTesting internal var modelUrlsOverride: List<String>? = null
  @VisibleForTesting internal var expectedSha256ByUrlOverride: Map<String, String>? = null
  @Volatile var wifiOnlyDownloadEnabled: Boolean = false

  private val _state = MutableStateFlow<HandModelState>(HandModelState.NotInstalled)
  val state: StateFlow<HandModelState> = _state.asStateFlow()

  private val managerExceptionHandler = CoroutineExceptionHandler { _, throwable ->
    Log.e(TAG, "Uncaught exception in HandModelManager background job", throwable)
    autoCheckQueued.set(false)
    autoDownloadTriggered.set(false)
    if (_state.value !is HandModelState.Ready) {
      _state.value =
        HandModelState.Error(
          "No se pudo completar la descarga: ${throwable.localizedMessage ?: "error de red"}"
        )
    }
  }

  private val managerScope =
    CoroutineScope(SupervisorJob() + Dispatchers.IO + managerExceptionHandler)
  private val autoCheckQueued = AtomicBoolean(false)
  private val autoDownloadTriggered = AtomicBoolean(false)
  private val transferMutex = Mutex()
  private val operationEpoch = AtomicInteger(0)
  private val activeTransferEpoch = AtomicInteger(-1)
  private val _modelGeneration = AtomicInteger(0)
  private val fileLock = Any()
  private val validationLock = Any()
  private val networkCallbackLock = Any()
  @Volatile private var activeConnection: HttpURLConnection? = null
  @Volatile private var lastAutoDownloadFailureMs = 0L
  @Volatile private var cachedValidationKey: String? = null
  @Volatile private var cachedValidationOk = false
  @Volatile private var cachedCompressedAssetSize: Long? = null
  @Volatile private var wifiNetworkCallback: ConnectivityManager.NetworkCallback? = null
  @Volatile private var registeredAppContext: Context? = null

  val modelGeneration: Int
    get() = _modelGeneration.get()

  private fun localModelFile(context: Context): File {
    val dir = File(context.filesDir, "models")
    if (!dir.exists()) dir.mkdirs()
    return File(dir, ASSET_NAME)
  }

  private data class FileMetaSnapshot(
    val exists: Boolean,
    val length: Long,
    val lastModified: Long,
    val key: String?,
    val cachedOk: Boolean?,
  )

  private data class SidecarMeta(
    val length: Long,
    val lastModified: Long,
    val sha256: String,
  )

  private fun sidecarMetaFile(modelFile: File): File =
    File(modelFile.parentFile, "$ASSET_NAME.meta")

  private fun backupModelFile(targetFile: File): File =
    File(targetFile.parentFile, "$ASSET_NAME.bak")

  private fun backupSidecarMetaFile(targetFile: File): File =
    File(targetFile.parentFile, "$ASSET_NAME.meta.bak")

  private fun partialDownloadFile(targetFile: File): File =
    File(targetFile.parentFile, "$ASSET_NAME.dl.part")

  private fun partialDownloadMetaFile(targetFile: File): File =
    File(targetFile.parentFile, "$ASSET_NAME.dl.part.meta")

  private data class ResumablePartialState(
    val offset: Long,
    val validator: String,
    val expectedFinalLength: Long,
  )

  private fun readSidecarMeta(modelFile: File): SidecarMeta? {
    val metaFile = sidecarMetaFile(modelFile)
    if (!metaFile.exists()) return null
    return runCatching {
        val lines = metaFile.readLines()
        if (lines.size < 3) return@runCatching null
        val len = lines[0].trim().toLongOrNull() ?: return@runCatching null
        val lastMod = lines[1].trim().toLongOrNull() ?: return@runCatching null
        val sha = lines[2].trim()
        if (len <= 100_000L || sha.length != 64) return@runCatching null
        SidecarMeta(len, lastMod, sha)
      }
      .getOrNull()
  }

  private fun writeSidecarMeta(modelFile: File, sha256: String) {
    runCatching {
      val metaFile = sidecarMetaFile(modelFile)
      val tmpMeta = File(modelFile.parentFile, "$ASSET_NAME.meta.tmp")
      FileOutputStream(tmpMeta).use { fos ->
        fos.write("${modelFile.length()}\n${modelFile.lastModified()}\n$sha256\n".toByteArray(Charsets.UTF_8))
        fos.flush()
        runCatching { fos.fd.sync() }
      }
      if (!tmpMeta.renameTo(metaFile)) {
        tmpMeta.copyTo(metaFile, overwrite = true)
        tmpMeta.delete()
      }
    }
  }

  private fun deleteSidecarMeta(modelFile: File) {
    runCatching { sidecarMetaFile(modelFile).delete() }
  }

  private fun readFileMetaAndCache(file: File): FileMetaSnapshot =
    synchronized(fileLock) {
      if (!file.exists()) {
        return@synchronized FileMetaSnapshot(false, 0L, 0L, null, false)
      }
      val length = file.length()
      val lastMod = file.lastModified()
      if (length <= 100_000L || length > Int.MAX_VALUE.toLong()) {
        file.delete()
        deleteSidecarMeta(file)
        cachedValidationKey = null
        cachedValidationOk = false
        return@synchronized FileMetaSnapshot(false, 0L, 0L, null, false)
      }
      val key = "${file.absolutePath}:$length:$lastMod"
      val cached = if (key == cachedValidationKey) cachedValidationOk else null
      FileMetaSnapshot(true, length, lastMod, key, cached)
    }

  private fun validateLocalModelWithoutHoldingFileLock(file: File): Long? {
    val meta = readFileMetaAndCache(file)
    if (!meta.exists || meta.key == null) return null
    meta.cachedOk?.let { ok -> return if (ok) meta.length else null }

    return synchronized(validationLock) {
      val recheck = readFileMetaAndCache(file)
      if (!recheck.exists || recheck.key == null) return@synchronized null
      recheck.cachedOk?.let { ok -> return@synchronized if (ok) recheck.length else null }

      val epochBefore = operationEpoch.get()
      val sidecar = readSidecarMeta(file)
      val fastSidecarValid =
        sidecar != null &&
          sidecar.length == recheck.length &&
          sidecar.lastModified == recheck.lastModified &&
          TaskArchiveValidator.hasValidZipHeaderAndEocd(file) &&
          TaskArchiveValidator.computeSha256Hex(file) == sidecar.sha256

      var computedSha256: String? = null
      val valid: Boolean
      var errorReason: String? = null
      if (fastSidecarValid) {
        valid = true
      } else {
        val validation = validateMediaPipeTaskFile(file)
        valid = validation.valid
        errorReason = validation.errorReason
        if (valid) {
          computedSha256 = TaskArchiveValidator.computeSha256Hex(file)
        }
      }

      synchronized(fileLock) {
        if (!file.exists()) return@synchronized null
        val afterKey = "${file.absolutePath}:${file.length()}:${file.lastModified()}"
        if (afterKey != recheck.key || operationEpoch.get() != epochBefore) {
          return@synchronized null
        }
        cachedValidationKey = afterKey
        cachedValidationOk = valid
        if (valid) {
          if (computedSha256 != null) {
            writeSidecarMeta(file, computedSha256)
          }
          file.length()
        } else {
          Log.w(TAG, "Deleting invalid local model: $errorReason")
          file.delete()
          deleteSidecarMeta(file)
          cachedValidationKey = null
          cachedValidationOk = false
          null
        }
      }
    }
  }

  private fun measureCompressedAssetSize(context: Context): Long? {
    cachedCompressedAssetSize?.let { return if (it > 100_000L) it else null }
    val measured =
      runCatching {
          context.assets.open(ASSET_NAME).use { stream ->
            val buf = ByteArray(16_384)
            var total = 0L
            while (true) {
              val read = stream.read(buf)
              if (read == -1) break
              total += read
            }
            total
          }
        }
        .getOrDefault(-1L)
    if (measured > 100_000L) {
      cachedCompressedAssetSize = measured
      return measured
    }
    return null
  }

  fun refreshState(context: Context): HandModelState {
    val currentEpoch = operationEpoch.get()
    if (activeTransferEpoch.get() == currentEpoch && _state.value is HandModelState.Downloading) {
      return _state.value
    }

    val assetSize =
      runCatching { context.assets.openFd(ASSET_NAME).use { it.length } }.getOrDefault(-1L)
    if (assetSize > 100_000L) {
      val ready = HandModelState.Ready("Incluido en APK", assetSize, isBundled = true)
      _state.value = ready
      return ready
    }
    val compressedAssetSize = measureCompressedAssetSize(context)
    if (compressedAssetSize != null) {
      val ready = HandModelState.Ready("Incluido en APK", compressedAssetSize, isBundled = true)
      _state.value = ready
      return ready
    }

    val targetFile = localModelFile(context)
    if (activeTransferEpoch.get() == -1 && !transferMutex.isLocked) {
      val modelDir = targetFile.parentFile
      synchronized(fileLock) {
        if (activeTransferEpoch.get() == -1 && !transferMutex.isLocked) {
          modelDir
            ?.listFiles()
            ?.filter {
              it.name.startsWith(ASSET_NAME) && it.name.endsWith(".tmp")
            }
            ?.forEach { it.delete() }
          pruneInvalidPartialFilesLocked(targetFile)
        }
      }
    }

    var validatedLength = validateLocalModelWithoutHoldingFileLock(targetFile)
    if (validatedLength == null && activeTransferEpoch.get() == -1 && !transferMutex.isLocked) {
      if (restoreBackupModelIfValid(targetFile)) {
        validatedLength = validateLocalModelWithoutHoldingFileLock(targetFile)
      }
    }
    if (activeTransferEpoch.get() == operationEpoch.get() && _state.value is HandModelState.Downloading) {
      return _state.value
    }
    if (validatedLength != null) {
      if (activeTransferEpoch.get() == -1 && !transferMutex.isLocked) {
        synchronized(fileLock) {
          if (activeTransferEpoch.get() == -1 && !transferMutex.isLocked) {
            backupModelFile(targetFile).delete()
            backupSidecarMetaFile(targetFile).delete()
          }
        }
      }
      val ready = HandModelState.Ready("Instalado en el dispositivo", validatedLength)
      _state.value = ready
      return ready
    }

    val current = _state.value
    if (
      current !is HandModelState.Downloading &&
        current !is HandModelState.Error &&
        current !is HandModelState.WaitingWifi
    ) {
      _state.value = HandModelState.NotInstalled
    }
    return _state.value
  }

  private fun pruneInvalidPartialFilesLocked(targetFile: File) {
    val partFile = partialDownloadFile(targetFile)
    val partMetaFile = partialDownloadMetaFile(targetFile)
    if (!partFile.exists() && !partMetaFile.exists()) return
    if (!partFile.exists() || !partMetaFile.exists()) {
      partFile.delete()
      partMetaFile.delete()
      return
    }
    val partLen = partFile.length()
    if (partLen <= 0L || partLen >= MAX_MODEL_BYTES) {
      partFile.delete()
      partMetaFile.delete()
      return
    }
    val parsedMeta = parsePartialMeta(partMetaFile)
    if (
      parsedMeta == null ||
        parsedMeta.validator.isBlank() ||
        (parsedMeta.expectedFinalLength > 0L && partLen >= parsedMeta.expectedFinalLength)
    ) {
      partFile.delete()
      partMetaFile.delete()
    }
  }

  private fun restoreBackupModelIfValid(targetFile: File): Boolean {
    val backupFile = backupModelFile(targetFile)
    val backupMetaFile = backupSidecarMetaFile(targetFile)
    if (!backupFile.exists()) {
      if (backupMetaFile.exists()) {
        synchronized(fileLock) { backupMetaFile.delete() }
      }
      return false
    }
    val backupValidation = validateMediaPipeTaskFile(backupFile)
    if (!backupValidation.valid) {
      synchronized(fileLock) {
        if (activeTransferEpoch.get() == -1 && !transferMutex.isLocked) {
          backupFile.delete()
          backupMetaFile.delete()
        }
      }
      return false
    }
    return synchronized(fileLock) {
      if (activeTransferEpoch.get() != -1 || transferMutex.isLocked || !backupFile.exists()) {
        return@synchronized false
      }
      targetFile.delete()
      deleteSidecarMeta(targetFile)
      val restored = moveOrCopyFile(backupFile, targetFile)
      if (restored) {
        if (backupMetaFile.exists()) {
          moveOrCopyFile(backupMetaFile, sidecarMetaFile(targetFile))
        }
        cachedValidationKey = null
        cachedValidationOk = false
        _modelGeneration.incrementAndGet()
        true
      } else {
        false
      }
    }
  }

  fun isUnmeteredNetwork(context: Context): Boolean =
    runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
          caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
      }
      .onFailure { Log.w(TAG, "Failed to query unmetered network state", it) }
      .getOrDefault(false)

  fun hasActiveInternetConnection(context: Context): Boolean =
    runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
      }
      .onFailure { Log.w(TAG, "Failed to query active internet state", it) }
      .getOrDefault(true)

  fun setWifiOnlyPolicy(context: Context, enabled: Boolean) {
    val appCtx = context.applicationContext
    wifiOnlyDownloadEnabled = enabled
    if (!enabled) {
      unregisterWifiResumeCallback()
      if (_state.value is HandModelState.WaitingWifi) {
        ensureAutoDownloadStarted(appCtx)
      }
    }
  }

  private fun registerWifiResumeCallback(appContext: Context) {
    val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return
    synchronized(networkCallbackLock) {
      if (wifiNetworkCallback != null) return
      val callback =
        object : ConnectivityManager.NetworkCallback() {
          override fun onAvailable(network: Network) {
            val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
            if (
              caps != null &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            ) {
              onUnmeteredWifiAvailable(appContext)
            }
          }

          override fun onCapabilitiesChanged(
            network: Network,
            networkCapabilities: NetworkCapabilities,
          ) {
            if (
              networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            ) {
              onUnmeteredWifiAvailable(appContext)
            }
          }
        }
      val registered =
        runCatching {
            cm.registerDefaultNetworkCallback(callback)
            true
          }
          .getOrDefault(false)
      if (registered) {
        registeredAppContext = appContext.applicationContext
        wifiNetworkCallback = callback
      }
    }
  }

  internal fun releaseNetworkCallbacks() {
    unregisterWifiResumeCallback()
  }

  private fun unregisterWifiResumeCallback() {
    synchronized(networkCallbackLock) {
      val callback = wifiNetworkCallback ?: return
      val ctx = registeredAppContext
      wifiNetworkCallback = null
      registeredAppContext = null
      if (ctx != null) {
        runCatching {
          ctx.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(callback)
        }
      }
    }
  }

  private fun onUnmeteredWifiAvailable(appContext: Context) {
    unregisterWifiResumeCallback()
    if (
      _state.value is HandModelState.WaitingWifi &&
        autoDownloadTriggered.compareAndSet(false, true)
    ) {
      managerScope.launch {
        downloadOfficialModel(appContext, forceRestart = false, bypassWifiOnly = false)
      }
    }
  }

  /**
   * Automatically triggers background download on startup if no local model exists
   * and network policy permits (any active connection by default, or unmetered Wi-Fi when
   * [wifiOnlyDownloadEnabled] is enabled).
   */
  fun ensureAutoDownloadStarted(
    context: Context,
    retryCooldownMs: Long = 10_000L,
  ) {
    if (!autoCheckQueued.compareAndSet(false, true)) return
    val appCtx = context.applicationContext
    managerScope.launch {
      try {
        val current = refreshState(appCtx)
        if (current is HandModelState.Ready || current is HandModelState.Downloading) return@launch
        val hasNet = hasActiveInternetConnection(appCtx)
        if (modelUrlsOverride == null && !hasNet) {
          _state.value =
            HandModelState.Error(
              "Sin conexión a Internet. Conéctate a Wi-Fi o datos móviles para descargar el detector de mano."
            )
          return@launch
        }
        if (wifiOnlyDownloadEnabled && !isUnmeteredNetwork(appCtx)) {
          _state.value = HandModelState.WaitingWifi
          registerWifiResumeCallback(appCtx)
          return@launch
        }
        val now = SystemClock.elapsedRealtime()
        if (
          current is HandModelState.Error &&
            lastAutoDownloadFailureMs > 0L &&
            now - lastAutoDownloadFailureMs < retryCooldownMs
        ) {
          return@launch
        }
        if (autoDownloadTriggered.compareAndSet(false, true)) {
          downloadOfficialModel(appCtx)
        }
      } finally {
        autoCheckQueued.set(false)
      }
    }
  }

  fun loadModelBuffer(context: Context): ByteBuffer? {
    runCatching {
      context.assets.openFd(ASSET_NAME).use { afd ->
        val rawLength = afd.length
        if (rawLength in 100_001L..Int.MAX_VALUE.toLong()) {
          FileInputStream(afd.fileDescriptor).channel.use { channel ->
            val mapped =
              runCatching {
                  channel
                    .map(FileChannel.MapMode.READ_ONLY, afd.startOffset, rawLength)
                    .order(ByteOrder.nativeOrder())
                }
                .getOrNull()
            if (mapped != null && mapped.remaining() > 100_000) {
              return mapped
            }
            val size = rawLength.toInt()
            val buf = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
            channel.position(afd.startOffset)
            while (buf.hasRemaining()) {
              if (channel.read(buf) <= 0) break
            }
            if (!buf.hasRemaining()) {
              buf.rewind()
              return buf
            }
          }
        }
      }
    }

    runCatching {
      context.assets.open(ASSET_NAME).use { input ->
        val chunk = ByteArray(16_384)
        val baos = ByteArrayOutputStream(256_000)
        var total = 0L
        var read = input.read(chunk)
        while (read != -1) {
          if (total + read > MAX_MODEL_BYTES) {
            return null
          }
          baos.write(chunk, 0, read)
          total += read
          read = input.read(chunk)
        }
        if (total > 100_000L && total <= Int.MAX_VALUE.toLong()) {
          val bytes = baos.toByteArray()
          return ByteBuffer.allocateDirect(bytes.size).apply {
            order(ByteOrder.nativeOrder())
            put(bytes)
            rewind()
          }
        }
      }
    }

    val file = localModelFile(context)
    validateLocalModelWithoutHoldingFileLock(file) ?: return null
    synchronized(fileLock) {
      if (!file.exists()) return null
      val length = file.length()
      if (length <= 100_000L || length > Int.MAX_VALUE.toLong()) return null
      val key = "${file.absolutePath}:$length:${file.lastModified()}"
      if (key == cachedValidationKey && cachedValidationOk) {
        return runCatching {
            RandomAccessFile(file, "r").channel.use { channel ->
              val mapped =
                runCatching {
                    channel
                      .map(FileChannel.MapMode.READ_ONLY, 0L, length)
                      .order(ByteOrder.nativeOrder())
                  }
                  .getOrNull()
              if (mapped != null && mapped.remaining() > 100_000) {
                return@use mapped
              }
              val size = length.toInt()
              val buf = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
              while (buf.hasRemaining()) {
                if (channel.read(buf) <= 0) break
              }
              buf.flip()
              if (buf.remaining() > 100_000) buf else null
            }
          }
          .getOrNull()
      }
    }
    return null
  }

  suspend fun downloadOfficialModel(
    context: Context,
    forceRestart: Boolean = false,
    bypassWifiOnly: Boolean = false,
  ) {
    val appCtx = context.applicationContext ?: context
    val hasNet = hasActiveInternetConnection(appCtx)
    if (forceRestart && modelUrlsOverride == null && !hasNet) {
      _state.value =
        HandModelState.Error(
          "Sin conexión a Internet. Activa el Wi-Fi o datos móviles e inténtalo de nuevo."
        )
      return
    }
    if (
      !bypassWifiOnly &&
        wifiOnlyDownloadEnabled &&
        !isUnmeteredNetwork(appCtx) &&
        (modelUrlsOverride != null || hasNet)
    ) {
      val alreadyValidBeforeQueue =
        withContext(Dispatchers.IO) {
          val ok = validateLocalModelWithoutHoldingFileLock(localModelFile(appCtx)) != null
          if (ok) refreshState(appCtx)
          ok
        }
      if (!alreadyValidBeforeQueue) {
        autoDownloadTriggered.set(false)
        _state.value = HandModelState.WaitingWifi
        registerWifiResumeCallback(appCtx)
      }
      return
    }
    unregisterWifiResumeCallback()
    val requestEpoch =
      if (forceRestart) {
        val next = operationEpoch.incrementAndGet()
        runCatching { activeConnection?.disconnect() }
        autoDownloadTriggered.set(false)
        _state.value = HandModelState.Downloading(0.01f)
        next
      } else {
        operationEpoch.get()
      }
    transferMutex.withLock {
      if (operationEpoch.get() != requestEpoch) {
        autoDownloadTriggered.set(false)
        return
      }
      val epoch = operationEpoch.get()
      val alreadyValid =
        withContext(Dispatchers.IO) {
          val ok = validateLocalModelWithoutHoldingFileLock(localModelFile(appCtx)) != null
          if (ok) refreshState(appCtx)
          ok
        }
      if (alreadyValid) return
      activeTransferEpoch.set(epoch)
      _state.value = HandModelState.Downloading(0.02f)

      try {
        val result =
          withContext(Dispatchers.IO) {
            val targetFile = localModelFile(appCtx)
            var lastError: HandModelState.Error? = null
            val urls = modelUrlsOverride ?: OFFICIAL_MODEL_URLS

            for (urlString in urls) {
              if (operationEpoch.get() != epoch) {
                return@withContext null
              }
              val partFile = partialDownloadFile(targetFile)
              val partMetaFile = partialDownloadMetaFile(targetFile)
              var connection: HttpURLConnection? = null
              var currentValidator = ""
              var expectedFinalLength = -1L
              try {
                var resumableState = readResumableState(partFile, partMetaFile, urlString)
                var resumeOffset = resumableState?.offset ?: 0L
                var validatorHeader = resumableState?.validator
                currentValidator = validatorHeader.orEmpty()
                var openRes =
                  openConnectionFollowingRedirects(
                    initialUrl = urlString,
                    expectedEpoch = epoch,
                    rangeStart = resumeOffset.takeIf { it > 0L && !validatorHeader.isNullOrBlank() },
                    ifRangeValidator = validatorHeader,
                  )
                if (
                  openRes is RedirectConnectionResult.Connected &&
                    openRes.connection.responseCode == 416 &&
                    resumeOffset > 0L
                ) {
                  runCatching { openRes.connection.disconnect() }
                  if (activeConnection === openRes.connection) activeConnection = null
                  partFile.delete()
                  partMetaFile.delete()
                  resumableState = null
                  resumeOffset = 0L
                  validatorHeader = null
                  currentValidator = ""
                  openRes =
                    openConnectionFollowingRedirects(
                      initialUrl = urlString,
                      expectedEpoch = epoch,
                      rangeStart = null,
                      ifRangeValidator = null,
                    )
                }

                when (openRes) {
                  RedirectConnectionResult.Cancelled -> return@withContext null
                  is RedirectConnectionResult.Failed -> {
                    Log.w(TAG, "Model download redirect failure from $urlString: ${openRes.message}")
                    lastError = HandModelState.Error(openRes.message)
                    continue
                  }
                  is RedirectConnectionResult.Connected -> {
                    connection = openRes.connection
                  }
                }
                val activeConn = connection
                val code = activeConn.responseCode
                if (operationEpoch.get() != epoch) {
                  return@withContext null
                }
                if (code !in 200..299) {
                  Log.w(TAG, "Model download HTTP $code from $urlString")
                  lastError = HandModelState.Error("Error del servidor (HTTP $code) al descargar")
                  continue
                }
                val contentType = activeConn.contentType?.lowercase(Locale.ROOT).orEmpty()
                if (
                  contentType.contains("text/html") ||
                    contentType.contains("application/json") ||
                    contentType.contains("text/plain")
                ) {
                  Log.w(TAG, "Unexpected content-type '$contentType' from $urlString")
                  lastError =
                    HandModelState.Error(
                      "Tu conexión o Wi-Fi devolvió una página web en vez del archivo del modelo"
                    )
                  continue
                }
                val isPartialAppend =
                  code == HttpURLConnection.HTTP_PARTIAL &&
                    resumeOffset > 0L &&
                    !validatorHeader.isNullOrBlank() &&
                    contentRangeStartsAt(activeConn.getHeaderField("Content-Range"), resumeOffset)
                val effectiveResumeOffset = if (isPartialAppend) resumeOffset else 0L
                val expectedContentRangeTotal =
                  if (isPartialAppend) {
                    parseContentRangeTotalLength(activeConn.getHeaderField("Content-Range"))
                  } else {
                    null
                  }
                val declaredContentLength = activeConn.contentLengthLong
                expectedFinalLength =
                  when {
                    expectedContentRangeTotal != null && expectedContentRangeTotal > 0L ->
                      expectedContentRangeTotal
                    !isPartialAppend && declaredContentLength > 0L -> declaredContentLength
                    isPartialAppend && declaredContentLength > 0L ->
                      effectiveResumeOffset + declaredContentLength
                    else -> -1L
                  }
                if (expectedFinalLength > MAX_MODEL_BYTES || declaredContentLength > MAX_MODEL_BYTES) {
                  partFile.delete()
                  partMetaFile.delete()
                  lastError = HandModelState.Error(appCtx.getString(R.string.error_model_too_large))
                  continue
                }
                if (
                  isPartialAppend &&
                    resumableState != null &&
                    resumableState.expectedFinalLength > 0L &&
                    expectedFinalLength > 0L &&
                    resumableState.expectedFinalLength != expectedFinalLength
                ) {
                  partFile.delete()
                  partMetaFile.delete()
                  lastError = HandModelState.Error(appCtx.getString(R.string.error_model_incomplete))
                  continue
                }
                val responseValidator =
                  activeConn.getHeaderField("ETag")?.takeIf { it.isNotBlank() }
                    ?: activeConn.getHeaderField("Last-Modified")?.takeIf { it.isNotBlank() }
                    ?: ""
                currentValidator =
                  if (responseValidator.isNotBlank()) {
                    responseValidator
                  } else if (isPartialAppend) {
                    validatorHeader.orEmpty()
                  } else {
                    ""
                  }
                if (currentValidator.isNotBlank()) {
                  writePartialMeta(partMetaFile, urlString, currentValidator, expectedFinalLength)
                } else {
                  partMetaFile.delete()
                  if (!isPartialAppend) {
                    partFile.delete()
                  }
                }

                val expectedMd5Base64 = extractExpectedMd5Header(activeConn)
                val md5Digest =
                  if (effectiveResumeOffset == 0L) {
                    runCatching { MessageDigest.getInstance("MD5") }.getOrNull()
                  } else {
                    null
                  }
                val totalBytes =
                  (if (expectedFinalLength > 0L) expectedFinalLength else 7_500_000L)
                    .coerceAtLeast(1L)
                var downloaded = effectiveResumeOffset
                var exceededCap = false
                activeConn.inputStream.use { input ->
                  FileOutputStream(partFile, isPartialAppend).use { output ->
                    val buffer = ByteArray(16_384)
                    var read = input.read(buffer)
                    while (read != -1) {
                      coroutineContext.ensureActive()
                      if (operationEpoch.get() != epoch) {
                        return@withContext null
                      }
                      if (downloaded + read > MAX_MODEL_BYTES) {
                        exceededCap = true
                        break
                      }
                      output.write(buffer, 0, read)
                      md5Digest?.update(buffer, 0, read)
                      downloaded += read
                      if (operationEpoch.get() == epoch) {
                        _state.value =
                          HandModelState.Downloading(
                            (downloaded.toFloat() / totalBytes).coerceIn(0.02f, 0.99f)
                          )
                      }
                      read = input.read(buffer)
                    }
                    output.flush()
                    runCatching { output.fd.sync() }
                  }
                }
                if (operationEpoch.get() != epoch) {
                  return@withContext null
                }
                if (exceededCap) {
                  partFile.delete()
                  partMetaFile.delete()
                  lastError = HandModelState.Error(appCtx.getString(R.string.error_model_too_large))
                  continue
                }
                if (expectedFinalLength > 0L && partFile.length() != expectedFinalLength) {
                  if (partFile.length() > expectedFinalLength || currentValidator.isBlank()) {
                    partFile.delete()
                    partMetaFile.delete()
                  }
                  lastError = HandModelState.Error(appCtx.getString(R.string.error_model_incomplete))
                  continue
                }
                if (expectedMd5Base64 != null) {
                  val actualMd5Bytes =
                    md5Digest?.digest() ?: computeFileMd5Bytes(partFile)
                  val actualMd5 =
                    actualMd5Bytes?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
                  if (actualMd5 == null || !actualMd5.equals(expectedMd5Base64, ignoreCase = false)) {
                    partFile.delete()
                    partMetaFile.delete()
                    lastError = HandModelState.Error(appCtx.getString(R.string.error_model_checksum_mismatch))
                    continue
                  }
                }
                val expectedSha256 = expectedSha256ByUrlOverride?.get(urlString)
                if (!TaskArchiveValidator.verifySha256Hex(partFile, expectedSha256)) {
                  partFile.delete()
                  partMetaFile.delete()
                  lastError = HandModelState.Error(appCtx.getString(R.string.error_model_checksum_mismatch))
                  continue
                }
                val validation =
                  if (partFile.length() < 100_000L) {
                    TaskValidationResult(false, "Descarga incompleta (${partFile.length()} bytes)")
                  } else {
                    validateMediaPipeTaskFile(partFile)
                  }
                if (!validation.valid) {
                  Log.w(TAG, "Downloaded model validation failed: ${validation.errorReason}")
                  partFile.delete()
                  partMetaFile.delete()
                  lastError =
                    HandModelState.Error(
                      validation.errorReason ?: "Archivo de modelo inválido o incompleto"
                    )
                  continue
                }
                val sha256Hex = TaskArchiveValidator.computeSha256Hex(partFile)
                if (!commitTempFile(partFile, targetFile, expectedEpoch = epoch, sha256Hex = sha256Hex)) {
                  if (operationEpoch.get() != epoch) {
                    return@withContext null
                  }
                  lastError = HandModelState.Error("No se pudo guardar el modelo en el dispositivo")
                  continue
                }
                partMetaFile.delete()
                return@withContext HandModelState.Ready(
                  "Descargado (${(targetFile.length() / 1_048_576f).let { String.format(Locale.US, "%.1f", it) }} MB)",
                  targetFile.length(),
                )
              } catch (ce: CancellationException) {
                throw ce
              } catch (t: Throwable) {
                if (currentValidator.isBlank() || partFile.length() <= 0L) {
                  partFile.delete()
                  partMetaFile.delete()
                } else if (expectedFinalLength > 0L && partFile.length() >= expectedFinalLength) {
                  partFile.delete()
                  partMetaFile.delete()
                }
                if (operationEpoch.get() != epoch) {
                  return@withContext null
                }
                Log.w(TAG, "Model download error from $urlString", t)
                lastError =
                  HandModelState.Error(
                    "Sin conexión o error de red: ${t.localizedMessage ?: "revisa tu Internet"}"
                  )
              } finally {
                if (activeConnection === connection) {
                  activeConnection = null
                }
                runCatching { connection?.disconnect() }
              }
            }
            lastError ?: HandModelState.Error("No se pudo descargar el modo de máxima precisión")
          }
        activeTransferEpoch.compareAndSet(epoch, -1)
        if (result != null && operationEpoch.get() == epoch) {
          _state.value = result
          if (result is HandModelState.Error) {
            lastAutoDownloadFailureMs = SystemClock.elapsedRealtime()
            autoDownloadTriggered.set(false)
          } else if (result is HandModelState.Ready) {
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
        activeTransferEpoch.compareAndSet(epoch, -1)
      }
    }
  }

  private data class ParsedPartialMeta(
    val url: String,
    val validator: String,
    val expectedFinalLength: Long,
  )

  private fun parsePartialMeta(partMetaFile: File): ParsedPartialMeta? {
    if (!partMetaFile.exists()) return null
    return runCatching {
        val lines = partMetaFile.readLines()
        if (lines.size < 2) return@runCatching null
        val url = lines[0].trim()
        val validator = lines[1].trim()
        val expectedLength = lines.getOrNull(2)?.trim()?.toLongOrNull() ?: -1L
        if (url.isEmpty() || validator.isEmpty()) return@runCatching null
        ParsedPartialMeta(url, validator, expectedLength)
      }
      .getOrNull()
  }

  private fun readResumableState(
    partFile: File,
    partMetaFile: File,
    urlString: String,
  ): ResumablePartialState? {
    if (!partFile.exists() || !partMetaFile.exists()) {
      partFile.delete()
      partMetaFile.delete()
      return null
    }
    val len = partFile.length()
    if (len <= 0L || len >= MAX_MODEL_BYTES) {
      partFile.delete()
      partMetaFile.delete()
      return null
    }
    val meta = parsePartialMeta(partMetaFile)
    if (
      meta == null ||
        meta.url != urlString ||
        meta.validator.isBlank() ||
        (meta.expectedFinalLength > 0L && len >= meta.expectedFinalLength)
    ) {
      partFile.delete()
      partMetaFile.delete()
      return null
    }
    return ResumablePartialState(
      offset = len,
      validator = meta.validator,
      expectedFinalLength = meta.expectedFinalLength,
    )
  }

  private fun writePartialMeta(
    partMetaFile: File,
    urlString: String,
    validator: String,
    expectedFinalLength: Long,
  ) {
    if (validator.isBlank()) {
      runCatching { partMetaFile.delete() }
      return
    }
    runCatching {
      partMetaFile.writeText(
        "$urlString\n${validator.trim()}\n$expectedFinalLength\n",
        Charsets.UTF_8,
      )
    }
  }

  private fun contentRangeStartsAt(header: String?, expectedStart: Long): Boolean {
    if (header.isNullOrBlank()) return false
    val trimmed = header.trim()
    return trimmed.startsWith("bytes $expectedStart-", ignoreCase = true)
  }

  private fun parseContentRangeTotalLength(header: String?): Long? {
    if (header.isNullOrBlank()) return null
    val slashIdx = header.lastIndexOf('/')
    if (slashIdx < 0 || slashIdx + 1 >= header.length) return null
    return header.substring(slashIdx + 1).trim().toLongOrNull()
  }

  private fun computeFileMd5Bytes(file: File): ByteArray? =
    runCatching {
        val digest = MessageDigest.getInstance("MD5")
        val buf = ByteArray(16_384)
        FileInputStream(file).use { fis ->
          var read = fis.read(buf)
          while (read != -1) {
            digest.update(buf, 0, read)
            read = fis.read(buf)
          }
        }
        digest.digest()
      }
      .getOrNull()

  private sealed interface RedirectConnectionResult {
    data object Cancelled : RedirectConnectionResult

    data class Connected(val connection: HttpURLConnection) : RedirectConnectionResult

    data class Failed(val message: String) : RedirectConnectionResult
  }

  @VisibleForTesting
  internal fun isAllowedDownloadUrl(
    url: URL,
    allowInsecureLoopback: Boolean = modelUrlsOverride != null,
  ): Boolean = TaskArchiveValidator.isAllowedDownloadUrl(url, allowInsecureLoopback)

  private fun openConnectionFollowingRedirects(
    initialUrl: String,
    expectedEpoch: Int,
    rangeStart: Long? = null,
    ifRangeValidator: String? = null,
  ): RedirectConnectionResult {
    val allowInsecureLoopback = modelUrlsOverride != null
    var currentUrl = initialUrl
    repeat(5) {
      if (operationEpoch.get() != expectedEpoch) return RedirectConnectionResult.Cancelled
      val parsedUrl =
        runCatching { URL(currentUrl) }.getOrNull()
          ?: return RedirectConnectionResult.Failed("URL de descarga inválida")
      if (!isAllowedDownloadUrl(parsedUrl, allowInsecureLoopback)) {
        return RedirectConnectionResult.Failed("Protocolo no seguro al descargar el modelo")
      }
      val conn =
        (parsedUrl.openConnection() as HttpURLConnection).apply {
          connectTimeout = 10_000
          readTimeout = 15_000
          useCaches = false
          instanceFollowRedirects = false
          setRequestProperty("User-Agent", "GestoCam-Android/1.0")
          setRequestProperty("Accept", "application/octet-stream, */*")
          if (rangeStart != null && rangeStart > 0L && !ifRangeValidator.isNullOrBlank()) {
            setRequestProperty("Range", "bytes=$rangeStart-")
            setRequestProperty("If-Range", ifRangeValidator)
          }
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
      if (code in listOf(301, 302, 303, 307, 308)) {
        val location = conn.getHeaderField("Location")
        if (activeConnection === conn) activeConnection = null
        runCatching { conn.disconnect() }
        if (location.isNullOrBlank()) {
          return RedirectConnectionResult.Failed("Error del servidor (HTTP $code)")
        }
        val nextUrl =
          runCatching { URL(parsedUrl, location) }.getOrNull()
            ?: return RedirectConnectionResult.Failed("Redirección inválida al descargar el modelo")
        if (!isAllowedDownloadUrl(nextUrl, allowInsecureLoopback)) {
          return RedirectConnectionResult.Failed("Redirección no segura bloqueada")
        }
        currentUrl = nextUrl.toString()
      } else {
        return RedirectConnectionResult.Connected(conn)
      }
    }
    return RedirectConnectionResult.Failed("Demasiadas redirecciones al descargar el modelo")
  }

  suspend fun importFromUri(context: Context, uri: Uri) {
    val appCtx = context.applicationContext ?: context
    val epoch = operationEpoch.incrementAndGet()
    runCatching { activeConnection?.disconnect() }
    transferMutex.withLock {
      if (operationEpoch.get() != epoch) return
      activeTransferEpoch.set(epoch)
      _state.value = HandModelState.Downloading(0.3f)
      try {
        val result =
          withContext(Dispatchers.IO) {
            val targetFile = localModelFile(appCtx)
            val tempFile = File(targetFile.parentFile, "$ASSET_NAME.$epoch.import.tmp")
            try {
              var totalCopied = 0L
              var exceededCap = false
              appCtx.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempFile).use { output ->
                  val buffer = ByteArray(16_384)
                  var read = input.read(buffer)
                  while (read != -1) {
                    coroutineContext.ensureActive()
                    if (totalCopied + read > MAX_MODEL_BYTES) {
                      exceededCap = true
                      break
                    }
                    output.write(buffer, 0, read)
                    totalCopied += read
                    read = input.read(buffer)
                  }
                  output.flush()
                  runCatching { output.fd.sync() }
                }
              } ?: return@withContext HandModelState.Error("No se pudo abrir el archivo seleccionado")

              if (operationEpoch.get() != epoch) {
                tempFile.delete()
                return@withContext null
              }
              if (exceededCap) {
                tempFile.delete()
                return@withContext HandModelState.Error(appCtx.getString(R.string.error_model_too_large))
              }
              val validation =
                if (tempFile.length() < 100_000L) {
                  TaskValidationResult(false, "El archivo no es un hand_landmarker.task válido")
                } else {
                  validateMediaPipeTaskFile(tempFile)
                }
              if (!validation.valid) {
                tempFile.delete()
                return@withContext HandModelState.Error(
                  validation.errorReason ?: "El archivo no es un hand_landmarker.task válido"
                )
              }
              val sha256Hex = TaskArchiveValidator.computeSha256Hex(tempFile)
              if (!commitTempFile(tempFile, targetFile, expectedEpoch = epoch, sha256Hex = sha256Hex)) {
                tempFile.delete()
                if (operationEpoch.get() != epoch) {
                  return@withContext null
                }
                return@withContext HandModelState.Error("No se pudo guardar el archivo seleccionado")
              }
              HandModelState.Ready("Importado desde archivo", targetFile.length())
            } catch (ce: CancellationException) {
              tempFile.delete()
              throw ce
            } catch (t: Throwable) {
              tempFile.delete()
              HandModelState.Error("Error importando: ${t.localizedMessage ?: "archivo inválido"}")
            }
          }
        activeTransferEpoch.compareAndSet(epoch, -1)
        if (result != null && operationEpoch.get() == epoch) {
          _state.value = result
        }
      } catch (ce: CancellationException) {
        activeTransferEpoch.compareAndSet(epoch, -1)
        if (operationEpoch.get() == epoch) {
          refreshState(appCtx)
        }
        throw ce
      } finally {
        activeTransferEpoch.compareAndSet(epoch, -1)
      }
    }
  }

  internal fun extractExpectedMd5Header(connection: HttpURLConnection): String? =
    TaskArchiveValidator.extractExpectedMd5Header(connection)

  @VisibleForTesting
  internal fun setStateForTest(state: HandModelState) {
    _state.value = state
  }

  @VisibleForTesting
  internal fun validateMediaPipeTaskFile(file: File): TaskValidationResult =
    TaskArchiveValidator.validateMediaPipeTaskFile(file, MAX_MODEL_BYTES)

  private fun moveOrCopyFile(source: File, destination: File): Boolean {
    if (source.renameTo(destination)) {
      return true
    }
    return runCatching {
        source.copyTo(destination, overwrite = true)
        FileOutputStream(destination, true).use { fos -> runCatching { fos.fd.sync() } }
        source.delete()
        true
      }
      .getOrDefault(false)
  }

  @VisibleForTesting
  internal fun commitTempFileForTest(
    tempFile: File,
    context: Context,
    sha256Hex: String? = null,
    forceCopyFailure: Boolean = false,
  ): Boolean {
    val epoch = operationEpoch.get()
    return commitTempFile(
      tempFile = tempFile,
      targetFile = localModelFile(context),
      expectedEpoch = epoch,
      sha256Hex = sha256Hex,
      forceCopyFailureForTest = forceCopyFailure,
    )
  }

  private fun commitTempFile(
    tempFile: File,
    targetFile: File,
    expectedEpoch: Int,
    sha256Hex: String? = null,
    forceCopyFailureForTest: Boolean = false,
  ): Boolean {
    synchronized(fileLock) {
      if (operationEpoch.get() != expectedEpoch) return false
      cachedValidationKey = null
      cachedValidationOk = false
      runCatching {
        RandomAccessFile(tempFile, "rw").use { raf -> raf.fd.sync() }
      }
      val backupFile = backupModelFile(targetFile)
      val backupMetaFile = backupSidecarMetaFile(targetFile)
      backupFile.delete()
      backupMetaFile.delete()
      val sidecarFile = sidecarMetaFile(targetFile)
      val hadBackup = targetFile.exists() && moveOrCopyFile(targetFile, backupFile)
      if (hadBackup && sidecarFile.exists()) {
        moveOrCopyFile(sidecarFile, backupMetaFile)
      }
      val committed =
        if (forceCopyFailureForTest) {
          runCatching { targetFile.writeBytes(byteArrayOf(0x01, 0x02, 0x03)) }
          false
        } else if (!targetFile.exists() && tempFile.renameTo(targetFile)) {
          true
        } else {
          moveOrCopyFile(tempFile, targetFile)
        }
      if (committed) {
        if (hadBackup) {
          backupFile.delete()
          backupMetaFile.delete()
        }
        if (sha256Hex != null) {
          writeSidecarMeta(targetFile, sha256Hex)
        } else {
          deleteSidecarMeta(targetFile)
        }
        _modelGeneration.incrementAndGet()
        return true
      }
      targetFile.delete()
      deleteSidecarMeta(targetFile)
      if (hadBackup && backupFile.exists()) {
        moveOrCopyFile(backupFile, targetFile)
        if (backupMetaFile.exists()) {
          moveOrCopyFile(backupMetaFile, sidecarFile)
        }
      }
      return false
    }
  }

  private fun cleanupDownloadStagingFiles(modelFile: File) {
    modelFile.parentFile
      ?.listFiles()
      ?.filter {
        it.name.startsWith(ASSET_NAME) &&
          (it.name.endsWith(".tmp") ||
            it.name.endsWith(".dl.part") ||
            it.name.endsWith(".dl.part.meta"))
      }
      ?.forEach { it.delete() }
  }

  private fun cleanupTransientFiles(modelFile: File) {
    modelFile.parentFile
      ?.listFiles()
      ?.filter {
        it.name.startsWith(ASSET_NAME) &&
          (it.name.endsWith(".tmp") ||
            it.name.endsWith(".bak") ||
            it.name.endsWith(".meta.bak") ||
            it.name.endsWith(".dl.part") ||
            it.name.endsWith(".dl.part.meta"))
      }
      ?.forEach { it.delete() }
  }

  fun cancelDownload(context: Context) {
    unregisterWifiResumeCallback()
    operationEpoch.incrementAndGet()
    activeTransferEpoch.set(-1)
    runCatching { activeConnection?.disconnect() }
    activeConnection = null
    autoDownloadTriggered.set(false)
    val modelFile = localModelFile(context)
    synchronized(fileLock) {
      cleanupDownloadStagingFiles(modelFile)
    }
    _state.value = HandModelState.NotInstalled
    refreshState(context)
  }

  fun deleteLocalModel(context: Context) {
    unregisterWifiResumeCallback()
    synchronized(fileLock) {
      operationEpoch.incrementAndGet()
      runCatching { activeConnection?.disconnect() }
      activeConnection = null
      autoDownloadTriggered.set(false)
      lastAutoDownloadFailureMs = 0L
      cachedValidationKey = null
      cachedValidationOk = false
      val modelFile = localModelFile(context)
      modelFile.delete()
      deleteSidecarMeta(modelFile)
      cleanupTransientFiles(modelFile)
      _modelGeneration.incrementAndGet()
    }
    _state.value = HandModelState.NotInstalled
    refreshState(context)
  }
}
