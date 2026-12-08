package com.aistudio.gestocam.vnxrkq.vision

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Monitors device IMU (gyroscope for ego-motion compensation), hardware infrared proximity,
 * and thermal status so the vision analyzer avoids false positives when moving the phone
 * and throttles gracefully under thermal stress.
 */
class SensorFusionMonitor(context: Context) : SensorEventListener {
  private val appContext = context.applicationContext
  private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
  private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager

  private val gyroSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
  private val proximitySensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_PROXIMITY)
  private val maxProximityRange: Float = proximitySensor?.maximumRange ?: 5f

  private val lock = Any()
  @Volatile private var rawGyroEma: Float = 0f
  @Volatile private var lastGyroUpdateMs: Long = 0L

  val gyroAngularSpeedRadSec: Float
    get() = currentGyroSpeedRadSec(SystemClock.elapsedRealtime())

  @Volatile var isNearProximityHardware: Boolean = false
    private set

  enum class ThermalThrottleLevel {
    NONE,
    MODERATE,
    SEVERE,
    CRITICAL,
  }

  @Volatile var isThermalThrottled: Boolean = false
    private set

  @Volatile var thermalThrottleLevel: ThermalThrottleLevel = ThermalThrottleLevel.NONE
    private set

  @Volatile private var started = false
  private var thermalListener: Any? = null

  fun start() {
    synchronized(lock) {
      if (started) return
      started = true
      gyroSensor?.let {
        runCatching { sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
      }
      proximitySensor?.let {
        runCatching { sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
      }

      val pm = powerManager
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && pm != null) {
        runCatching {
          updateThermalStatus(pm.currentThermalStatus)
          val listener =
            PowerManager.OnThermalStatusChangedListener { status -> updateThermalStatus(status) }
          thermalListener = listener
          pm.addThermalStatusListener(listener)
        }
      }
    }
  }

  fun stop() {
    synchronized(lock) {
      if (!started) return
      started = false
      runCatching { sensorManager?.unregisterListener(this) }
      val pm = powerManager
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && pm != null) {
        (thermalListener as? PowerManager.OnThermalStatusChangedListener)?.let {
          runCatching { pm.removeThermalStatusListener(it) }
        }
      }
      thermalListener = null
      rawGyroEma = 0f
      lastGyroUpdateMs = 0L
      isNearProximityHardware = false
      isThermalThrottled = false
      thermalThrottleLevel = ThermalThrottleLevel.NONE
    }
  }

  fun isScreenInteractive(): Boolean {
    return powerManager?.isInteractive ?: true
  }

  private fun updateThermalStatus(status: Int) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      thermalThrottleLevel =
        when {
          status >= PowerManager.THERMAL_STATUS_CRITICAL -> ThermalThrottleLevel.CRITICAL
          status >= PowerManager.THERMAL_STATUS_SEVERE -> ThermalThrottleLevel.SEVERE
          status >= PowerManager.THERMAL_STATUS_MODERATE -> ThermalThrottleLevel.MODERATE
          else -> ThermalThrottleLevel.NONE
        }
      isThermalThrottled = thermalThrottleLevel != ThermalThrottleLevel.NONE
    }
  }

  @VisibleForTesting
  internal fun setThermalStatusForTest(status: Int) {
    updateThermalStatus(status)
  }

  @VisibleForTesting
  internal fun recordGyroMagnitudeForTest(magRadSec: Float, nowMs: Long) {
    updateGyroEma(magRadSec, nowMs)
  }

  private fun updateGyroEma(magRadSec: Float, nowMs: Long) {
    synchronized(lock) {
      val prevMs = lastGyroUpdateMs
      val decayed =
        if (prevMs > 0L && nowMs > prevMs) {
          val dtMs = nowMs - prevMs
          rawGyroEma * exp(-dtMs / GYRO_DECAY_TAU_MS).toFloat()
        } else {
          rawGyroEma
        }
      rawGyroEma = decayed * 0.55f + magRadSec * 0.45f
      lastGyroUpdateMs = nowMs
    }
  }

  private fun currentGyroSpeedRadSec(nowMs: Long): Float {
    val (ema, updatedAt) = synchronized(lock) { rawGyroEma to lastGyroUpdateMs }
    if (updatedAt <= 0L || ema < 0.005f) return 0f
    val ageMs = (nowMs - updatedAt).coerceAtLeast(0L)
    if (ageMs > GYRO_STALE_RESET_MS) return 0f
    return if (ageMs == 0L) ema else ema * exp(-ageMs / GYRO_DECAY_TAU_MS).toFloat()
  }

  override fun onSensorChanged(event: SensorEvent?) {
    if (event == null) return
    when (event.sensor.type) {
      Sensor.TYPE_GYROSCOPE -> {
        val wx = event.values[0]
        val wy = event.values[1]
        val wz = event.values[2]
        val mag = sqrt(wx * wx + wy * wy + wz * wz)
        updateGyroEma(mag, SystemClock.elapsedRealtime())
      }
      Sensor.TYPE_PROXIMITY -> {
        val dist = event.values[0]
        isNearProximityHardware = dist < maxProximityRange && dist < 3.5f
      }
    }
  }

  override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

  companion object {
    private const val GYRO_DECAY_TAU_MS = 180.0
    private const val GYRO_STALE_RESET_MS = 900L
  }
}
