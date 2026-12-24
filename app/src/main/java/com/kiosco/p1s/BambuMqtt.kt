package com.kiosco.p1s

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.IMqttMessageListener
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Conexion MQTT con una impresora Bambu Lab de la serie P1 en modo LAN + Developer Mode.
 *
 * Protocolo (comunidad / Home Assistant / bambu):
 *   host  = IP local de la impresora
 *   port  = 8883 (MQTT sobre TLS)
 *   user  = "bblp"
 *   pass  = codigo de acceso LAN (el que muestra la pantalla de la P1S)
 *   sub   = device/{serial}/report
 *   pub   = device/{serial}/request
 *
 * Nota de seguridad: la P1S usa un certificado TLS autofirmado que no se puede
 * validar contra una CA. Aqui confiamos en el certificado porque el usuario
 * introduce manualmente la IP local de SU impresora. Mejora pendiente (TODO):
 * fijar (pin) la huella del certificado tras la primera conexion.
 */
class BambuMqtt(
    private val scope: CoroutineScope,
    private val onReport: (JSONObject) -> Unit,
    // state: connecting|connected|noprinter|offline|error
    private val onStatus: (connected: Boolean, msg: String, state: String) -> Unit,
    private val hasNetwork: () -> Boolean = { true }
) {
    private var client: MqttClient? = null
    private var serial: String = ""
    @Volatile var connected = false
        private set

    /** Comprueba si la impresora responde en su puerto MQTT (8883) antes de intentar TLS. */
    private fun reachable(ip: String, port: Int = 8883, timeoutMs: Int = 3000): Boolean =
        try { Socket().use { it.connect(InetSocketAddress(ip, port), timeoutMs); true } }
        catch (e: Exception) { false }

    fun connect(ip: String, serial: String, accessCode: String) {
        this.serial = serial
        scope.launch(Dispatchers.IO) {
            try {
                disconnectInternal()
                onStatus(false, "Buscando la impresora…", "connecting")

                // 1) ¿Alcanzamos la impresora? Así distinguimos "sin red" de
                //    "impresora no encontrada" en vez de un error genérico.
                if (!reachable(ip)) {
                    if (!hasNetwork()) onStatus(false, "El dispositivo no tiene red", "offline")
                    else onStatus(false, "No se encuentra la impresora en $ip", "noprinter")
                    return@launch
                }

                val uri = "ssl://$ip:8883"
                val c = MqttClient(uri, MqttClient.generateClientId(), MemoryPersistence())
                val opts = MqttConnectOptions().apply {
                    userName = "bblp"
                    password = accessCode.toCharArray()
                    isCleanSession = true
                    connectionTimeout = 8
                    keepAliveInterval = 30
                    isAutomaticReconnect = true
                    socketFactory = trustAllSocketFactory()
                    // La P1S presenta un CN que no coincide con la IP: desactivamos la
                    // verificacion del hostname (el pin del cert es el TODO de seguridad).
                    isHttpsHostnameVerificationEnabled = false
                }
                c.connect(opts)
                client = c
                userId = null                 // LAN: sin user_id
                c.subscribe("device/$serial/report", 0, IMqttMessageListener { _, message ->
                    handleMessage(message)
                })
                connected = true
                onStatus(true, "Conectado a $ip", "connected")
                requestFullStatus()           // pushall: pide el estado completo al conectar
            } catch (e: Exception) {
                connected = false
                Log.e(TAG, "connect error", e)
                onStatus(false, "Error de conexión: ${e.message}", "error")
            }
        }
    }

    /**
     * Conexion por la NUBE de Bambu (control remoto). Mismo protocolo de topicos
     * (device/{serial}/report|request) pero contra el broker en la nube, con el
     * usuario u_<id> y el token JWT como contrasena.
     */
    fun connectCloud(mqttHost: String, mqttUser: String, token: String, serial: String) {
        this.serial = serial
        scope.launch(Dispatchers.IO) {
            try {
                disconnectInternal()
                onStatus(false, "Conectando con la nube de Bambu…", "connecting")
                if (!hasNetwork()) { onStatus(false, "El dispositivo no tiene red", "offline"); return@launch }
                if (token.isBlank()) {
                    onStatus(false, "No hay sesión de nube; vuelve a iniciar sesión", "error")
                    return@launch
                }
                if (mqttUser.isBlank()) {
                    onStatus(false, "Sesión iniciada pero falta el usuario de la cuenta (dímelo para ajustarlo)", "error")
                    return@launch
                }

                val uri = "ssl://$mqttHost:8883"
                val c = MqttClient(uri, MqttClient.generateClientId(), MemoryPersistence())
                val opts = MqttConnectOptions().apply {
                    userName = mqttUser
                    password = token.toCharArray()
                    isCleanSession = true
                    connectionTimeout = 10
                    keepAliveInterval = 30
                    isAutomaticReconnect = true
                    socketFactory = trustAllSocketFactory()
                    isHttpsHostnameVerificationEnabled = false
                }
                c.connect(opts)
                client = c
                userId = mqttUser.removePrefix("u_").ifBlank { null }
                c.subscribe("device/$serial/report", 0, IMqttMessageListener { _, message ->
                    handleMessage(message)
                })
                connected = true
                onStatus(true, "Conectada (nube)", "connected")
                requestFullStatus()
            } catch (e: Exception) {
                connected = false
                Log.e(TAG, "cloud connect error", e)
                val code = (e as? org.eclipse.paho.client.mqttv3.MqttException)?.let { " (código ${it.reasonCode})" } ?: ""
                onStatus(false, "Error de acceso a la nube: ${e.message}$code", "error")
            }
        }
    }

    private fun handleMessage(message: MqttMessage) {
        try {
            val json = JSONObject(String(message.payload))
            onReport(json)
        } catch (e: Exception) {
            Log.w(TAG, "report no-JSON", e)
        }
    }

    fun disconnect() = scope.launch(Dispatchers.IO) { disconnectInternal() }

    private fun disconnectInternal() {
        try {
            client?.let { if (it.isConnected) it.disconnect(); it.close() }
        } catch (_: Exception) {}
        client = null
        connected = false
    }

    // ---- Ordenes -----------------------------------------------------------

    /**
     * Id de usuario de la cuenta (solo en modo nube). La documentacion de la API
     * (OpenBambuAPI, mqtt.md) lo incluye en los comandos como "user_id".
     */
    @Volatile private var userId: String? = null

    private fun publish(payload: JSONObject) = scope.launch(Dispatchers.IO) {
        try {
            // Añade user_id a cada comando (solo en nube).
            userId?.let { uid ->
                payload.keys().forEach { k -> payload.optJSONObject(k)?.put("user_id", uid) }
            }
            client?.publish("device/$serial/request", payload.toString().toByteArray(), 0, false)
        } catch (e: Exception) {
            Log.e(TAG, "publish error", e)
            onStatus(connected, "No se pudo enviar la orden: ${e.message}", if (connected) "connected" else "noprinter")
        }
    }

    /** Contador de comandos (la documentacion indica incrementarlo en cada orden). */
    private var seqCounter = 0L
    @Synchronized private fun seq(): String { seqCounter += 1; return seqCounter.toString() }

    /** Pide el volcado completo de estado (equivalente al "pushall"). */
    fun requestFullStatus() = publish(
        JSONObject().put("pushing", JSONObject()
            .put("sequence_id", seq()).put("command", "pushall"))
    )

    fun pause() = printCmd("pause")
    fun resume() = printCmd("resume")
    fun stop() = printCmd("stop")

    private fun printCmd(cmd: String) = publish(
        JSONObject().put("print", JSONObject()
            .put("sequence_id", seq()).put("command", cmd))
    )

    /** Envia una linea de G-code (mover ejes, home, etc.). */
    fun gcode(line: String) = publish(
        JSONObject().put("print", JSONObject()
            .put("sequence_id", seq())
            .put("command", "gcode_line")
            .put("param", if (line.endsWith("\n")) line else "$line\n"))
    )

    fun home() = gcode("G28")
    fun moveAxis(axis: String, deltaMm: Int, feed: Int = 3000) {
        // Movimiento relativo en UN solo mensaje (como tools/bambu_test.py).
        // No se usa M211: desactivaria los limites de software.
        gcode("G91\nG1 $axis$deltaMm F$feed\nG90")
    }

    fun setNozzleTemp(celsius: Int) = gcode("M104 S$celsius")
    fun setBedTemp(celsius: Int) = gcode("M140 S$celsius")

    fun setLight(on: Boolean) = publish(
        JSONObject().put("system", JSONObject()
            .put("sequence_id", seq())
            .put("command", "ledctrl")
            .put("led_node", "chamber_light")
            .put("led_mode", if (on) "on" else "off")
            .put("led_on_time", 500)
            .put("led_off_time", 500)
            .put("loop_times", 0)
            .put("interval_time", 0))
    )

    /** Lanza la impresion de un fichero ya subido a la impresora por FTP. */
    fun printFile(fileName: String, plateIdx: Int = 1) = publish(
        JSONObject().put("print", JSONObject()
            .put("sequence_id", seq())
            .put("command", "project_file")
            .put("param", "Metadata/plate_$plateIdx.gcode")
            .put("url", "ftp:///$fileName")
            .put("bed_type", "auto")
            .put("timelapse", false)
            .put("flow_cali", false)
            .put("bed_leveling", true)
            .put("use_ams", true))
    )

    // ---- TLS ---------------------------------------------------------------

    private fun trustAllSocketFactory() = run {
        val tm = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        })
        SSLContext.getInstance("TLS").apply { init(null, tm, SecureRandom()) }.socketFactory
    }

    companion object { private const val TAG = "BambuMqtt" }
}
