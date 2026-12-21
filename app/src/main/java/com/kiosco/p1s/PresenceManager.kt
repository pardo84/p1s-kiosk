package com.kiosco.p1s

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager

/**
 * Enciende la pantalla al detectar presencia.
 *
 * Capa 1 (siempre): sensor de proximidad -> gesto de "pasar la mano" (a pocos cm).
 * Capa 2 (siempre): acelerometro -> golpe/vibracion en la mesa.
 * Capa 3 (opcional, en PresenceCamera.kt): camara frontal para detectar a 1-2 m.
 *
 * El sensor de proximidad de la mayoria de moviles solo alcanza unos centimetros,
 * por eso para "encender al pasar por delante" a mayor distancia se recomienda la
 * capa 3 (camara frontal). Aqui va la deteccion por sensores, barata en bateria.
 */
class PresenceManager(ctx: Context, private val onWake: () -> Unit) : SensorEventListener {

    private val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val proximity: Sensor? = sm.getDefaultSensor(Sensor.TYPE_PROXIMITY)
    private val accel: Sensor? = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private var lastNear = false
    private var lastAccel = 0f
    private var running = false

    fun start() {
        if (running) return
        running = true
        proximity?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        accel?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
    }

    fun stop() {
        if (!running) return
        running = false
        sm.unregisterListener(this)
    }

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_PROXIMITY -> {
                val near = e.values[0] < (proximity?.maximumRange ?: 5f)
                // Transicion lejos -> cerca -> lejos: gesto de mano.
                if (lastNear && !near) onWake()
                lastNear = near
            }
            Sensor.TYPE_ACCELEROMETER -> {
                val mag = kotlin.math.sqrt(e.values[0]*e.values[0] + e.values[1]*e.values[1] + e.values[2]*e.values[2])
                if (lastAccel != 0f && kotlin.math.abs(mag - lastAccel) > 3.0f) onWake()
                lastAccel = mag
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
