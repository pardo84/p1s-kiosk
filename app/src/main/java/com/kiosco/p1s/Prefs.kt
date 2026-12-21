package com.kiosco.p1s

import android.content.Context

/** Configuracion persistente del kiosco (impresora, modo conexion, preferencias de pantalla). */
class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("p1s_kiosk", Context.MODE_PRIVATE)

    var printerIp: String
        get() = sp.getString("ip", "") ?: ""
        set(v) = sp.edit().putString("ip", v).apply()

    var serial: String
        get() = sp.getString("serial", "") ?: ""
        set(v) = sp.edit().putString("serial", v).apply()

    /** Codigo de acceso LAN que aparece en la pantalla de la P1S. */
    var accessCode: String
        get() = sp.getString("access", "") ?: ""
        set(v) = sp.edit().putString("access", v).apply()

    /** "lan" o "cloud". */
    var mode: String
        get() = sp.getString("mode", "lan") ?: "lan"
        set(v) = sp.edit().putString("mode", v).apply()

    /** "auto" (giroscopio), "portrait" o "landscape". */
    var orientation: String
        get() = sp.getString("orientation", "auto") ?: "auto"
        set(v) = sp.edit().putString("orientation", v).apply()

    /** Encender pantalla al detectar presencia. */
    var presenceWake: Boolean
        get() = sp.getBoolean("presence", true)
        set(v) = sp.edit().putBoolean("presence", v).apply()

    /** Vigilancia IA de fallos activada. */
    var aiWatch: Boolean
        get() = sp.getBoolean("ai", false)
        set(v) = sp.edit().putBoolean("ai", v).apply()

    /** URL de camara externa opcional (RTSP/MJPEG en la red local). Vacio = camara de la P1S. */
    var externalCamUrl: String
        get() = sp.getString("extcam", "") ?: ""
        set(v) = sp.edit().putString("extcam", v).apply()

    /** URL del servidor de laminado local (p. ej. tu PC con Orca/Cura). Vacio = desactivado. */
    var slicerServer: String
        get() = sp.getString("slicer", "") ?: ""
        set(v) = sp.edit().putString("slicer", v).apply()
}
