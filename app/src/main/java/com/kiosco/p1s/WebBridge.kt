package com.kiosco.p1s

import android.webkit.JavascriptInterface
import org.json.JSONObject

/**
 * Puente entre la interfaz web (kiosco, en assets/web) y el motor nativo.
 * Todo lo que la UI invoca como `window.Native.xxx(...)` llega aqui.
 */
class WebBridge(
    private val prefs: Prefs,
    private val mqtt: BambuMqtt,
    private val ui: UiActions
) {
    /** Acciones que deben ejecutarse en el hilo de UI (Activity). */
    interface UiActions {
        fun applyOrientation(mode: String)
        fun setPresenceWake(on: Boolean)
        fun openMakerWorld()
        fun checkUpdate()
        fun scanConfig(target: String)
        fun cloudLogin(email: String, password: String)
        fun cloudLoginCode(code: String)
        fun cloudConnect()
        fun cloudLogout()
        fun startCamera()
        fun stopCamera()
        fun toast(msg: String)
    }

    /** Camara de la P1S (solo LAN): la pestaña Camara pide y para el stream. */
    @JavascriptInterface fun startCamera() = ui.startCamera()
    @JavascriptInterface fun stopCamera() = ui.stopCamera()

    // ---- Configuracion -----------------------------------------------------

    /** Version y serial de compilacion (se muestra en Ajustes). */
    @JavascriptInterface
    fun appInfo(): String = JSONObject()
        .put("version", BuildConfig.VERSION_NAME)
        .put("versionCode", BuildConfig.VERSION_CODE)
        .put("serial", BuildConfig.BUILD_SERIAL)
        .toString()

    @JavascriptInterface
    fun getConfig(): String = JSONObject()
        .put("ip", prefs.printerIp)
        .put("serial", prefs.serial)
        .put("access", prefs.accessCode)
        .put("mode", prefs.mode)
        .put("orientation", prefs.orientation)
        .put("presence", prefs.presenceWake)
        .put("ai", prefs.aiWatch)
        .put("extcam", prefs.externalCamUrl)
        .put("slicer", prefs.slicerServer)
        .toString()

    @JavascriptInterface
    fun saveConfig(ip: String, serial: String, access: String, mode: String) {
        prefs.printerIp = ip.trim()
        prefs.serial = serial.trim()
        prefs.accessCode = access.trim()
        prefs.mode = mode
    }

    @JavascriptInterface fun setExternalCam(url: String) { prefs.externalCamUrl = url.trim() }
    @JavascriptInterface fun setSlicerServer(url: String) { prefs.slicerServer = url.trim() }

    // ---- Modo Nube (cuenta Bambu) -----------------------------------------

    @JavascriptInterface fun setCloudRegion(region: String) { prefs.cloudRegion = region }
    @JavascriptInterface fun getCloudInfo(): String = JSONObject()
        .put("email", prefs.cloudEmail)
        .put("loggedIn", prefs.cloudToken.isNotBlank())
        .put("region", prefs.cloudRegion)
        .toString()

    @JavascriptInterface fun cloudLogin(email: String, password: String) =
        ui.cloudLogin(email.trim(), password)
    @JavascriptInterface fun cloudLoginCode(code: String) = ui.cloudLoginCode(code.trim())
    @JavascriptInterface fun cloudLogout() = ui.cloudLogout()

    @JavascriptInterface
    fun setOrientation(mode: String) {
        prefs.orientation = mode
        ui.applyOrientation(mode)
    }

    @JavascriptInterface
    fun setPresenceWake(on: Boolean) {
        prefs.presenceWake = on
        ui.setPresenceWake(on)
    }

    @JavascriptInterface fun setAiWatch(on: Boolean) { prefs.aiWatch = on }

    // ---- Conexion y control ------------------------------------------------

    @JavascriptInterface
    fun connect() {
        if (prefs.mode == "cloud") { ui.cloudConnect(); return }
        if (prefs.printerIp.isEmpty() || prefs.serial.isEmpty() || prefs.accessCode.isEmpty()) {
            ui.toast("Faltan datos de la impresora (IP, nº de serie o código de acceso).")
            return
        }
        mqtt.connect(prefs.printerIp, prefs.serial, prefs.accessCode)
    }

    @JavascriptInterface fun disconnect() = run { mqtt.disconnect() }
    @JavascriptInterface fun requestStatus() = run { mqtt.requestFullStatus() }
    @JavascriptInterface fun pause() = run { mqtt.pause() }
    @JavascriptInterface fun resume() = run { mqtt.resume() }
    @JavascriptInterface fun stop() = run { mqtt.stop() }
    @JavascriptInterface fun home() = run { mqtt.home() }
    @JavascriptInterface fun setLight(on: Boolean) = run { mqtt.setLight(on) }
    @JavascriptInterface fun moveAxis(axis: String, delta: Int) = run { mqtt.moveAxis(axis, delta) }
    @JavascriptInterface fun setNozzleTemp(c: Int) = run { mqtt.setNozzleTemp(c) }
    @JavascriptInterface fun setBedTemp(c: Int) = run { mqtt.setBedTemp(c) }
    @JavascriptInterface fun printFile(name: String) = run { mqtt.printFile(name) }

    @JavascriptInterface fun openMakerWorld() = ui.openMakerWorld()
    @JavascriptInterface fun checkUpdate() = ui.checkUpdate()

    /** Abre la camara para leer IP/serie/codigo de la pantalla de la P1S. */
    @JavascriptInterface fun scanConfig(target: String) = ui.scanConfig(target)

    @JavascriptInterface fun log(msg: String) = run { ui.toast(msg) }
}
