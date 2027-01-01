package com.kiosco.p1s

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Actividad unica del kiosco. Carga la interfaz web a pantalla completa, la conecta
 * con el motor nativo y gestiona orientacion (giroscopio) y encendido por presencia.
 */
class MainActivity : AppCompatActivity(), WebBridge.UiActions {

    private lateinit var web: WebView
    private lateinit var prefs: Prefs
    private lateinit var mqtt: BambuMqtt
    private lateinit var presence: PresenceManager
    private lateinit var updater: Updater
    private lateinit var scanLauncher: ActivityResultLauncher<Intent>

    private val cloud = BambuCloud()
    private var pendingCloudKind = ""   // "verifyCode" | "tfa"
    private var pendingTfaKey = ""
    private var pendingEmail = ""

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)

        // Mantener la pantalla encendida mientras el kiosco esta en primer plano.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        mqtt = BambuMqtt(
            scope = lifecycleScope,
            onReport = { json -> pushReport(json) },
            onStatus = { connected, msg, state -> pushStatus(connected, msg, state) },
            hasNetwork = { hasNetwork() }
        )

        web = WebView(this)
        setContentView(web)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = true
            allowContentAccess = true
            cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
        }
        web.addJavascriptInterface(WebBridge(prefs, mqtt, this), "Native")
        web.loadUrl("file:///android_asset/web/index.html")

        // Resultado del escaner de camara: devuelve IP/serie/codigo a la UI web.
        scanLauncher = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { res ->
            if (res.resultCode == Activity.RESULT_OK) {
                val d = res.data
                val json = JSONObject()
                    .put("ip", d?.getStringExtra("ip") ?: "")
                    .put("serial", d?.getStringExtra("serial") ?: "")
                    .put("access", d?.getStringExtra("access") ?: "")
                    .toString().replace("\\", "\\\\").replace("'", "\\'")
                web.evaluateJavascript("window.onScanConfig && window.onScanConfig('$json')", null)
            }
        }

        presence = PresenceManager(this) { wakeScreen() }

        updater = Updater(this, lifecycleScope) { msg -> toast(msg) }
        updater.checkInBackground(silent = true)   // comprobar actualizaciones al arrancar

        applyOrientation(prefs.orientation)
        applyImmersive()
    }

    // ---- Puente hacia la UI web -------------------------------------------

    private fun pushReport(json: JSONObject) = runOnUiThread {
        val safe = json.toString().replace("\\", "\\\\").replace("'", "\\'")
        web.evaluateJavascript("window.onPrinterReport && window.onPrinterReport('$safe')", null)
    }

    // ---- Camara de la P1S (LAN) -------------------------------------------

    private var camJob: kotlinx.coroutines.Job? = null

    override fun startCamera() {
        if (prefs.mode != "lan" || prefs.printerIp.isBlank() || prefs.accessCode.isBlank()) {
            pushCam("error", "La cámara de la P1S solo está disponible en modo LAN.")
            return
        }
        camJob?.cancel()
        camJob = lifecycleScope.launch {
            try {
                CameraClient(prefs.printerIp, prefs.accessCode, prefs.serial).frames()
                    .collect { jpeg ->
                        pushCam("frame", android.util.Base64.encodeToString(jpeg, android.util.Base64.NO_WRAP))
                    }
            } catch (e: Exception) {
                pushCam("error", "No se pudo abrir la cámara: ${e.message ?: "sin respuesta"}")
            }
        }
    }

    override fun stopCamera() {
        camJob?.cancel()
        camJob = null
    }

    private fun pushCam(kind: String, data: String) = runOnUiThread {
        val safe = data.replace("\\", "\\\\").replace("'", "\\'")
        web.evaluateJavascript("window.onCam && window.onCam('$kind', '$safe')", null)
    }

    private fun pushStatus(connected: Boolean, msg: String, state: String) = runOnUiThread {
        val m = msg.replace("\\", "\\\\").replace("'", "\\'")
        val s = state.replace("'", "\\'")
        web.evaluateJavascript("window.onConnStatus && window.onConnStatus($connected, '$m', '$s')", null)
    }

    /** ¿Hay alguna red activa (wifi/ethernet/datos) en el dispositivo? */
    private fun hasNetwork(): Boolean {
        return try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        } catch (e: Exception) { true }
    }

    // ---- WebBridge.UiActions ----------------------------------------------

    override fun applyOrientation(mode: String) = runOnUiThread {
        requestedOrientation = when (mode) {
            "portrait" -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            "landscape" -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR  // giroscopio
        }
    }

    override fun setPresenceWake(on: Boolean) {
        if (on) presence.start() else presence.stop()
    }

    override fun openMakerWorld() = runOnUiThread {
        startActivity(Intent(this, MakerWorldActivity::class.java))
    }

    override fun checkUpdate() = updater.checkInBackground(silent = false)

    override fun scanConfig(target: String) = runOnUiThread {
        scanLauncher.launch(Intent(this, ScannerActivity::class.java).putExtra("target", target))
    }

    // ---- Modo Nube (cuenta Bambu) -----------------------------------------

    override fun cloudLogin(email: String, password: String) {
        pendingEmail = email
        pushStatus(false, "Iniciando sesión en Bambu…", "connecting")
        lifecycleScope.launch(Dispatchers.IO) { handleLogin(cloud.login(prefs.cloudRegion, email, password)) }
    }

    override fun cloudLoginCode(code: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            val r = if (pendingCloudKind == "tfa")
                cloud.loginWithTfa(prefs.cloudRegion, pendingTfaKey, code)
            else cloud.loginWithCode(prefs.cloudRegion, pendingEmail, code)
            handleLogin(r)
        }
    }

    private fun handleLogin(r: BambuCloud.LoginResult) {
        when (r) {
            is BambuCloud.LoginResult.Success -> {
                val region = prefs.cloudRegion
                prefs.cloudEmail = pendingEmail
                prefs.cloudToken = r.token
                // Usuario MQTT: del token y, si no sale, del perfil de la cuenta.
                var user = r.mqttUser
                if (user.isBlank()) user = cloud.fetchMqttUser(region, r.token)
                prefs.cloudUser = user
                pendingCloudKind = ""; pendingTfaKey = ""
                val devs = try { cloud.bindList(region, r.token) } catch (e: Exception) { JSONArray() }
                // El nº de serie DEBE pertenecer a la cuenta (el escaneado puede ser erróneo).
                val serials = (0 until devs.length()).map { devs.getJSONObject(it).optString("dev_id") }
                if (prefs.serial !in serials && devs.length() == 1) prefs.serial = serials[0]
                // Diagnostico: ultima respuesta de Bambu, para ver el motivo si algo falla.
                val diag = "lista: ${cloud.diag}"
                pushCloud("onCloudLogin", JSONObject()
                    .put("status", "ok").put("email", pendingEmail)
                    .put("serial", prefs.serial).put("devices", devs)
                    .put("userOk", user.isNotBlank()).put("diag", diag))
                if (prefs.mode == "cloud" && prefs.serial.isNotBlank() && user.isNotBlank())
                    mqtt.connectCloud(cloud.mqttHost(region), prefs.cloudUser, prefs.cloudToken, prefs.serial)
            }
            is BambuCloud.LoginResult.NeedCode -> {
                pendingCloudKind = r.kind; pendingTfaKey = r.tfaKey
                if (r.kind == "verifyCode") cloud.sendVerifyCode(prefs.cloudRegion, pendingEmail)
                val msg = if (r.kind == "tfa") "Introduce el código de tu app de autenticación (2FA)."
                          else "Te hemos enviado un código al correo. Introdúcelo aquí."
                pushCloud("onCloudLogin", JSONObject().put("status", "needCode").put("kind", r.kind).put("msg", msg))
            }
            is BambuCloud.LoginResult.Error -> {
                pushStatus(false, r.msg, "error")
                pushCloud("onCloudLogin", JSONObject().put("status", "error").put("msg", r.msg))
            }
        }
    }

    override fun cloudConnect() {
        if (prefs.cloudToken.isBlank()) { toast("Inicia sesión en tu cuenta Bambu (Ajustes)."); return }
        if (prefs.serial.isBlank()) { toast("Elige una impresora de tu cuenta."); return }
        lifecycleScope.launch(Dispatchers.IO) {
            val region = prefs.cloudRegion
            // Si la sesión se guardó sin usuario MQTT, lo pedimos ahora al perfil de la cuenta.
            if (prefs.cloudUser.isBlank()) {
                prefs.cloudUser = cloud.fetchMqttUser(region, prefs.cloudToken)
            }
            if (prefs.cloudUser.isBlank()) {
                pushCloud("onCloudLogin", JSONObject().put("status", "error")
                    .put("msg", "No pude leer tu usuario de Bambu.")
                    .put("diag", "perfil: ${cloud.diag}"))
                return@launch
            }
            mqtt.connectCloud(cloud.mqttHost(region), prefs.cloudUser, prefs.cloudToken, prefs.serial)
        }
    }

    override fun cloudLogout() {
        prefs.clearCloud(); pendingCloudKind = ""; pendingTfaKey = ""
        mqtt.disconnect()
        pushCloud("onCloudLogin", JSONObject().put("status", "loggedOut"))
    }

    private fun pushCloud(fn: String, payload: JSONObject) = runOnUiThread {
        val s = payload.toString().replace("\\", "\\\\").replace("'", "\\'")
        web.evaluateJavascript("window.$fn && window.$fn('$s')", null)
    }

    override fun toast(msg: String) = runOnUiThread {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    // ---- Pantalla / presencia ---------------------------------------------

    private fun wakeScreen() = runOnUiThread {
        window.addFlags(
            WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        )
    }

    private fun applyImmersive() {
        @Suppress("DEPRECATION")
        web.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        )
    }

    override fun onResume() {
        super.onResume()
        applyImmersive()
        if (prefs.presenceWake) presence.start()
    }

    override fun onPause() {
        super.onPause()
        presence.stop()
        stopCamera()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersive()
    }

    override fun onDestroy() {
        mqtt.disconnect()
        super.onDestroy()
    }

    // Bloquear el boton atras para que no se salga del kiosco por error.
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { /* kiosco: no hacer nada */ }
}
