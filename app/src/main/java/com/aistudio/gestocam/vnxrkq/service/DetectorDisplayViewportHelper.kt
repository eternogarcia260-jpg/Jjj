package com.aistudio.gestocam.vnxrkq.service

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.view.Display
import android.view.Surface
import android.view.WindowManager

internal class DetectorDisplayViewportHelper(
  private val mainHandler: Handler,
  private val onDisplayChanged: (Context) -> Unit,
  private val appContextProvider: () -> Context?,
) {
  private var displayManager: DisplayManager? = null
  private var isDisplayListenerRegistered = false

  private val displayListener =
    object : DisplayManager.DisplayListener {
      override fun onDisplayAdded(displayId: Int) = Unit

      override fun onDisplayRemoved(displayId: Int) = Unit

      override fun onDisplayChanged(displayId: Int) {
        if (displayId != Display.DEFAULT_DISPLAY) return
        val ctx = appContextProvider() ?: return
        onDisplayChanged(ctx)
      }
    }

  fun register(appContext: Context) {
    if (isDisplayListenerRegistered) return
    val dm = appContext.getSystemService(DisplayManager::class.java) ?: return
    displayManager = dm
    runCatching {
      dm.registerDisplayListener(displayListener, mainHandler)
      isDisplayListenerRegistered = true
    }
  }

  fun unregister() {
    if (!isDisplayListenerRegistered) return
    runCatching { displayManager?.unregisterDisplayListener(displayListener) }
    isDisplayListenerRegistered = false
  }

  fun resolveCurrentDisplayRotation(context: Context): Int {
    val dm =
      displayManager ?: context.getSystemService(DisplayManager::class.java)?.also { displayManager = it }
    val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
    return display?.rotation ?: Surface.ROTATION_0
  }

  fun resolveViewportSize(context: Context): Pair<Int, Int> {
    val dm = context.resources.displayMetrics
    var vw = dm.widthPixels
    var vh = dm.heightPixels
    val wm = context.getSystemService(WindowManager::class.java)
    if (wm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      val b = runCatching { wm.maximumWindowMetrics.bounds }.getOrNull()
      if (b != null && b.width() > 0 && b.height() > 0) {
        vw = b.width()
        vh = b.height()
      }
    }
    return vw to vh
  }
}
