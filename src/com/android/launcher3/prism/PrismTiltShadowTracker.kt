// SPDX-License-Identifier: Apache-2.0
package com.android.launcher3.prism

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs

object PrismTiltShadowTracker : SensorEventListener {
    private const val ALPHA = 0.14f
    private const val MAX_G = 5.5f

    private var sensorManager: SensorManager? = null
    private var registered = false

    @Volatile var tiltX: Float = 0f
        private set
    @Volatile var tiltY: Float = 0f
        private set

    @JvmStatic
    fun startIfNeeded(context: Context) {
        val ds = PrismLauncherTheme.icons()?.dropShadow
        if (ds == null || !ds.enabled || !ds.sensorTiltEnabled) {
            stop()
            return
        }
        if (registered) return
        val sm = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        val sensor = sm.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            ?: return
        sensorManager = sm
        registered = sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
    }

    @JvmStatic
    fun stop() {
        if (!registered) return
        try {
            sensorManager?.unregisterListener(this)
        } catch (_: Throwable) {
        }
        registered = false
        tiltX = 0f
        tiltY = 0f
    }

    override fun onSensorChanged(event: SensorEvent) {
        val nx = (event.values[0] / MAX_G).coerceIn(-1f, 1f)
        val ny = ((event.values[1] - 4.5f) / MAX_G).coerceIn(-1f, 1f)
        val nextX = tiltX + ALPHA * (nx - tiltX)
        val nextY = tiltY + ALPHA * (ny - tiltY)
        if (abs(nextX - tiltX) > 0.002f || abs(nextY - tiltY) > 0.002f) {
            tiltX = nextX
            tiltY = nextY
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
