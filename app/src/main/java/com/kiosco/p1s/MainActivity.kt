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
