package com.aistudio.gestocam.vnxrkq.vision

import android.graphics.PixelFormat
import androidx.camera.core.ImageProxy

/**
 * Lightweight 8x6 luminance sampler for adaptive low-light exposure control.
 * Avoids per-frame U/V chroma grid allocations and unused background segmentation passes.
 */
object YuvLuminanceSampler {
  fun normalizedLumaFromRgb(r: Int, g: Int, b: Int): Float =
    ((0.299f * r + 0.587f * g + 0.114f * b) / 255f).coerceIn(0f, 1f)

  fun sampleMeanLuma(imageProxy: ImageProxy): Float {
    val planes = imageProxy.planes
    if (planes.isEmpty() || imageProxy.width <= 0 || imageProxy.height <= 0) return 0.5f
    val imgW = imageProxy.width
    val imgH = imageProxy.height
    val isSinglePlaneRgba =
      planes.size == 1 || imageProxy.format == PixelFormat.RGBA_8888
    val sampleCols = 8
    val sampleRows = 6
    var sum = 0f
    var count = 0

    if (isSinglePlaneRgba) {
      val rgbaPlane = planes[0]
      val buf = rgbaPlane.buffer
      val rowStride = rgbaPlane.rowStride
      val pixelStride = rgbaPlane.pixelStride.coerceAtLeast(4)
      val limit = buf.limit()
      for (gy in 0 until sampleRows) {
        val iy = (((gy + 0.5f) / sampleRows) * (imgH - 1)).toInt().coerceIn(0, imgH - 1)
        for (gx in 0 until sampleCols) {
          val ix = (((gx + 0.5f) / sampleCols) * (imgW - 1)).toInt().coerceIn(0, imgW - 1)
          val base = iy * rowStride + ix * pixelStride
          if (base >= 0 && base + 2 < limit) {
            val r = buf.get(base).toInt() and 0xFF
            val g = buf.get(base + 1).toInt() and 0xFF
            val b = buf.get(base + 2).toInt() and 0xFF
            sum += normalizedLumaFromRgb(r, g, b)
            count++
          }
        }
      }
    } else {
      val yPlane = planes[0]
      val yBuf = yPlane.buffer
      val yRowStride = yPlane.rowStride
      val yPixelStride = yPlane.pixelStride
      val limit = yBuf.limit()
      for (gy in 0 until sampleRows) {
        val iy = (((gy + 0.5f) / sampleRows) * (imgH - 1)).toInt().coerceIn(0, imgH - 1)
        for (gx in 0 until sampleCols) {
          val ix = (((gx + 0.5f) / sampleCols) * (imgW - 1)).toInt().coerceIn(0, imgW - 1)
          val yIdx = iy * yRowStride + ix * yPixelStride
          if (yIdx in 0 until limit) {
            sum += ((yBuf.get(yIdx).toInt() and 0xFF) / 255f).coerceIn(0f, 1f)
            count++
          }
        }
      }
    }
    return if (count > 0) (sum / count).coerceIn(0f, 1f) else 0.5f
  }
}
