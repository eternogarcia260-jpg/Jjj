package com.aistudio.gestocam.vnxrkq.vision

import android.util.Log
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

internal data class TaskValidationResult(val valid: Boolean, val errorReason: String? = null)

internal object TaskArchiveValidator {
  private const val TAG = "TaskArchiveValidator"
  private const val MAX_ZIP_ENTRIES = 256

  fun computeSha256Hex(file: File): String? {
    if (!file.exists() || !file.isFile) return null
    return runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16_384)
        FileInputStream(file).use { fis ->
          var read = fis.read(buf)
          while (read != -1) {
            digest.update(buf, 0, read)
            read = fis.read(buf)
          }
        }
        digest.digest().joinToString("") { byte -> "%02x".format(Locale.US, byte) }
      }
      .getOrNull()
  }

  /**
   * Fail-closed SHA-256 verification: when [expectedSha256] is provided, returns true only if
   * hashing succeeds and matches [expectedSha256] case-insensitively.
   */
  fun verifySha256Hex(file: File, expectedSha256: String?): Boolean {
    if (expectedSha256.isNullOrBlank()) return true
    val actual = computeSha256Hex(file) ?: return false
    return actual.equals(expectedSha256.trim(), ignoreCase = true)
  }

  fun hasValidZipHeaderAndEocd(file: File): Boolean {
    if (!file.exists() || file.length() < 50_000L) return false
    val head = ByteArray(64)
    val headLen =
      runCatching { FileInputStream(file).use { fis -> fis.read(head) } }.getOrDefault(0)
    if (headLen < 4) return false
    val pkOffset = findLocalZipHeaderOffset(head, headLen)
    if (pkOffset < 0) return false
    return runCatching { hasValidZipEocd(file, pkOffset) }.getOrDefault(false)
  }

  fun isAllowedDownloadUrl(url: URL, allowInsecureLoopback: Boolean): Boolean {
    val protocol = url.protocol.lowercase(Locale.ROOT)
    if (protocol == "https") return true
    if (protocol == "http" && allowInsecureLoopback) {
      val host = url.host.lowercase(Locale.ROOT)
      return host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "[::1]"
    }
    return false
  }

  fun extractExpectedMd5Header(connection: HttpURLConnection): String? {
    val values =
      connection.headerFields
        ?.entries
        ?.firstOrNull { it.key.equals("x-goog-hash", ignoreCase = true) }
        ?.value
        .orEmpty()
    val md5Regex = Regex("""md5=([A-Za-z0-9+/=]+)""")
    for (headerVal in values) {
      val match = md5Regex.find(headerVal)
      if (match != null) return match.groupValues[1]
    }
    return connection.getHeaderField("x-goog-hash")?.let { single ->
      md5Regex.find(single)?.groupValues?.getOrNull(1)
    }
  }

  fun validateMediaPipeTaskFile(
    file: File,
    maxModelBytes: Long = HandModelManager.MAX_MODEL_BYTES,
  ): TaskValidationResult {
    if (!file.exists() || file.length() < 50_000L) {
      return TaskValidationResult(false, "Archivo de modelo inválido o incompleto")
    }
    val head = ByteArray(64)
    val headLen =
      runCatching { FileInputStream(file).use { fis -> fis.read(head) } }.getOrDefault(0)
    if (headLen > 0) {
      val prefix = String(head, 0, headLen, Charsets.UTF_8).trimStart().lowercase(Locale.ROOT)
      if (
        prefix.startsWith("<html") ||
          prefix.startsWith("<!doc") ||
          prefix.startsWith("<head") ||
          prefix.startsWith("<?xml") ||
          prefix.startsWith("{")
      ) {
        return TaskValidationResult(
          false,
          "Tu conexión bloqueó la descarga (página web o portal Wi-Fi)",
        )
      }
    }

    if (headLen < 4) {
      return TaskValidationResult(false, "Archivo comprimido dañado o incompleto")
    }
    val pkOffset = findLocalZipHeaderOffset(head, headLen)
    if (pkOffset < 0) {
      return TaskValidationResult(false, "Archivo comprimido dañado o incompleto")
    }
    val eocdOk = runCatching { hasValidZipEocd(file, pkOffset) }.getOrDefault(false)
    if (!eocdOk) {
      return TaskValidationResult(false, "Archivo comprimido dañado o incompleto")
    }

    // MediaPipe .task bundles prepend 2 NUL alignment bytes before PK\x03\x04 so embedded
    // FlatBuffers sit on a 4-byte boundary. Fall back to ZipInputStream from pkOffset.
    if (pkOffset == 0) {
      val zipFileAttempt =
        runCatching { validateTaskWithZipFile(file, maxModelBytes) }.getOrNull()
      if (zipFileAttempt != null) return zipFileAttempt
    }
    return validateTaskWithZipInputStream(file, pkOffset, maxModelBytes)
  }

  private fun findLocalZipHeaderOffset(head: ByteArray, headLen: Int): Int {
    for (i in 0..(headLen - 4)) {
      if (
        head[i] == 0x50.toByte() &&
          head[i + 1] == 0x4B.toByte() &&
          head[i + 2] == 0x03.toByte() &&
          head[i + 3] == 0x04.toByte()
      ) {
        return i
      }
      if (head[i] != 0.toByte()) return -1
    }
    return -1
  }

  private fun hasValidZipEocd(file: File, minCdOffset: Int): Boolean {
    val fileLen = file.length()
    if (fileLen < 22L) return false
    val tailSize = minOf(fileLen, 65_557L).toInt()
    val tail = ByteArray(tailSize)
    RandomAccessFile(file, "r").use { raf ->
      raf.seek(fileLen - tailSize)
      raf.readFully(tail)
    }
    for (pos in (tailSize - 22) downTo 0) {
      if (
        tail[pos] == 0x50.toByte() &&
          tail[pos + 1] == 0x4B.toByte() &&
          tail[pos + 2] == 0x05.toByte() &&
          tail[pos + 3] == 0x06.toByte()
      ) {
        val commentLen =
          (tail[pos + 20].toInt() and 0xFF) or ((tail[pos + 21].toInt() and 0xFF) shl 8)
        if (commentLen != tailSize - (pos + 22)) continue
        val cdSize =
          (tail[pos + 12].toLong() and 0xFFL) or
            ((tail[pos + 13].toLong() and 0xFFL) shl 8) or
            ((tail[pos + 14].toLong() and 0xFFL) shl 16) or
            ((tail[pos + 15].toLong() and 0xFFL) shl 24)
        val cdOffset =
          (tail[pos + 16].toLong() and 0xFFL) or
            ((tail[pos + 17].toLong() and 0xFFL) shl 8) or
            ((tail[pos + 18].toLong() and 0xFFL) shl 16) or
            ((tail[pos + 19].toLong() and 0xFFL) shl 24)
        val eocdAbsOffset = (fileLen - tailSize) + pos
        val isZip64 = cdOffset == 0xFFFF_FFFFL || cdSize == 0xFFFF_FFFFL
        if (isZip64 || (cdOffset >= minCdOffset && cdOffset + cdSize <= eocdAbsOffset)) {
          return true
        }
      }
    }
    return false
  }

  private fun validateTaskWithZipFile(file: File, maxModelBytes: Long): TaskValidationResult {
    val maxTotalDecompressedBytes = maxModelBytes * 2L
    var zipFile: ZipFile? = null
    return try {
      zipFile = ZipFile(file)
      var entryCount = 0
      var totalDecompressedBytes = 0L
      var hasValidTflite = false
      val chunk = ByteArray(16_384)
      val header = ByteArray(8)
      val entries = zipFile.entries()
      while (entries.hasMoreElements()) {
        entryCount++
        if (entryCount > MAX_ZIP_ENTRIES) {
          return TaskValidationResult(false, "Archivo comprimido demasiado complejo o no seguro")
        }
        val entry = entries.nextElement()
        if (entry.name.contains("..") || entry.name.startsWith("/") || entry.name.contains("\\")) {
          return TaskValidationResult(false, "Archivo comprimido no seguro")
        }
        if (!entry.isDirectory && entry.name.endsWith(".tflite", ignoreCase = true)) {
          if (entry.size > maxModelBytes) {
            return TaskValidationResult(false, "Archivo comprimido demasiado grande o no seguro")
          }
          var headerLen = 0
          var entryBytes = 0L
          zipFile.getInputStream(entry).use { zis ->
            while (true) {
              val read = zis.read(chunk)
              if (read == -1) break
              if (
                entryBytes + read > maxModelBytes ||
                  totalDecompressedBytes + read > maxTotalDecompressedBytes
              ) {
                return TaskValidationResult(false, "Archivo comprimido demasiado grande o no seguro")
              }
              val copyLen = minOf(read, header.size - headerLen)
              if (copyLen > 0) {
                System.arraycopy(chunk, 0, header, headerLen, copyLen)
                headerLen += copyLen
              }
              entryBytes += read
              totalDecompressedBytes += read
            }
          }
          if (entryBytes >= 50_000L && hasTfl3Magic(header, headerLen)) {
            hasValidTflite = true
          }
        }
      }
      if (hasValidTflite) {
        TaskValidationResult(true)
      } else {
        TaskValidationResult(false, "El archivo descargado no contiene un modelo válido (.tflite)")
      }
    } finally {
      runCatching { zipFile?.close() }
    }
  }

  private fun validateTaskWithZipInputStream(
    file: File,
    pkOffset: Int,
    maxModelBytes: Long,
  ): TaskValidationResult {
    val maxTotalDecompressedBytes = maxModelBytes * 2L
    return try {
      var entryCount = 0
      var totalDecompressedBytes = 0L
      var hasValidTflite = false
      val chunk = ByteArray(16_384)
      val header = ByteArray(8)
      FileInputStream(file).use { rawFis ->
        var remainingSkip = pkOffset.toLong()
        while (remainingSkip > 0L) {
          val skipped = rawFis.skip(remainingSkip)
          if (skipped > 0L) {
            remainingSkip -= skipped
          } else {
            if (rawFis.read() == -1) {
              return TaskValidationResult(false, "Archivo comprimido dañado o incompleto")
            }
            remainingSkip--
          }
        }
        ZipInputStream(BufferedInputStream(rawFis, 32_768)).use { zis ->
          var entry = zis.nextEntry
          while (entry != null) {
            entryCount++
            if (entryCount > MAX_ZIP_ENTRIES) {
              return TaskValidationResult(false, "Archivo comprimido demasiado complejo o no seguro")
            }
            val name = entry.name
            if (name.contains("..") || name.startsWith("/") || name.contains("\\")) {
              return TaskValidationResult(false, "Archivo comprimido no seguro")
            }
            if (!entry.isDirectory && name.endsWith(".tflite", ignoreCase = true)) {
              var headerLen = 0
              var entryBytes = 0L
              while (true) {
                val read = zis.read(chunk)
                if (read == -1) break
                if (
                  entryBytes + read > maxModelBytes ||
                    totalDecompressedBytes + read > maxTotalDecompressedBytes
                ) {
                  return TaskValidationResult(
                    false,
                    "Archivo comprimido demasiado grande o no seguro",
                  )
                }
                val copyLen = minOf(read, header.size - headerLen)
                if (copyLen > 0) {
                  System.arraycopy(chunk, 0, header, headerLen, copyLen)
                  headerLen += copyLen
                }
                entryBytes += read
                totalDecompressedBytes += read
              }
              if (entryBytes >= 50_000L && hasTfl3Magic(header, headerLen)) {
                hasValidTflite = true
              }
            }
            zis.closeEntry()
            entry = zis.nextEntry
          }
        }
      }
      when {
        entryCount == 0 -> TaskValidationResult(false, "Archivo comprimido dañado o incompleto")
        hasValidTflite -> TaskValidationResult(true)
        else ->
          TaskValidationResult(false, "El archivo descargado no contiene un modelo válido (.tflite)")
      }
    } catch (t: Throwable) {
      Log.w(TAG, "Zip validation error for ${file.name}", t)
      TaskValidationResult(false, "Archivo comprimido dañado o incompleto")
    }
  }

  private fun hasTfl3Magic(header: ByteArray, headerLen: Int): Boolean =
    headerLen >= 8 &&
      header[4] == 'T'.code.toByte() &&
      header[5] == 'F'.code.toByte() &&
      header[6] == 'L'.code.toByte() &&
      header[7] == '3'.code.toByte()
}
