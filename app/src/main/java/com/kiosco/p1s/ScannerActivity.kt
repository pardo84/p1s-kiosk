package com.kiosco.p1s

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Escaner de configuracion: apunta la camara trasera a la pantalla de la P1S
 * (Ajustes -> Red/WLAN y Dispositivo) y extrae automaticamente IP, numero de
 * serie y codigo de acceso LAN.
 *
 * Todo el reconocimiento es EN EL DISPOSITIVO (ML Kit, sin internet): asi funciona
 * aunque la impresora/movil esten en una red local sin salida a internet.
 *  - Reconocimiento de texto (OCR): lee los campos visibles en la pantalla.
 *  - Lectura de codigos de barras/QR: si la pantalla mostrase un QR con los datos.
 *
 * Como la P1S reparte la info en dos pantallas (Red y Dispositivo), el escaner va
 * acumulando lo que detecta: el usuario puede barrer de una pantalla a otra. En
 * cuanto tiene los tres datos cierra solo; o el usuario pulsa "Usar datos".
 */
class ScannerActivity : AppCompatActivity() {

    private val match get() = ViewGroup.LayoutParams.MATCH_PARENT
    private val wrap get() = ViewGroup.LayoutParams.WRAP_CONTENT

    private lateinit var previewView: PreviewView
    private lateinit var rowIp: TextView
    private lateinit var rowSerial: TextView
    private lateinit var rowAccess: TextView
    private lateinit var useBtn: Button
    private lateinit var torchBtn: Button

    private val exec = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean(false)
    private var provider: ProcessCameraProvider? = null
    private var camera: androidx.camera.core.Camera? = null
    private var torchOn = false

    @Volatile private var ip: String? = null
    @Volatile private var serial: String? = null
    @Volatile private var access: String? = null
    @Volatile private var finished = false

    private val textRec = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val barcode = BarcodeScanning.getClient()

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCamera()
        else {
            Toast.makeText(this, "Se necesita la cámara para escanear.", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED) startCamera()
        else permLauncher.launch(Manifest.permission.CAMERA)
    }

    private fun dp(v: Int) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    // ---- Interfaz (construida en codigo, sin layout XML) -------------------

    private fun buildUi(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        previewView = PreviewView(this).apply {
            layoutParams = FrameLayout.LayoutParams(match, match)
        }
        root.addView(previewView)

        // Recuadro guia (transparente, con borde verde) para encuadrar la pantalla.
        val guide = View(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadius = dp(18).toFloat()
                setStroke(dp(3), Color.parseColor("#B322C55E"))
            }
            layoutParams = FrameLayout.LayoutParams(match, dp(300)).apply {
                gravity = Gravity.CENTER
                marginStart = dp(26); marginEnd = dp(26)
            }
        }
        root.addView(guide)

        val top = TextView(this).apply {
            text = "Apunta a la pantalla de la P1S\n(Ajustes → Red / WLAN · y Dispositivo)"
            setTextColor(Color.WHITE)
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(30), dp(16), dp(16))
            setBackgroundColor(Color.parseColor("#B3000000"))
            layoutParams = FrameLayout.LayoutParams(match, wrap).apply { gravity = Gravity.TOP }
        }
        root.addView(top)

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#D90B0F14"))
            setPadding(dp(20), dp(18), dp(20), dp(24))
            layoutParams = FrameLayout.LayoutParams(match, wrap).apply { gravity = Gravity.BOTTOM }
        }
        rowIp = row("IP", panel)
        rowSerial = row("Nº de serie", panel)
        rowAccess = row("Código de acceso", panel)

        val btns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(16), 0, 0)
        }
        val cancel = Button(this).apply {
            text = "Cancelar"; isAllCaps = false; textSize = 15f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#33FFFFFF"))
            layoutParams = LinearLayout.LayoutParams(0, wrap, 1f).apply { marginEnd = dp(8) }
            setOnClickListener { setResult(Activity.RESULT_CANCELED); finish() }
        }
        useBtn = Button(this).apply {
            text = "Usar datos"; isAllCaps = false; textSize = 15f; isEnabled = false
            setTextColor(Color.parseColor("#0f1419"))
            setBackgroundColor(Color.parseColor("#22c55e"))
            layoutParams = LinearLayout.LayoutParams(0, wrap, 1f).apply { marginStart = dp(8) }
            setOnClickListener { deliver() }
        }
        btns.addView(cancel); btns.addView(useBtn)
        panel.addView(btns)
        root.addView(panel)

        // Linterna (arriba a la derecha). Se muestra solo si el movil tiene flash.
        torchBtn = Button(this).apply {
            text = "🔦  Luz"; isAllCaps = false; textSize = 14f
            setTextColor(Color.WHITE)
            minWidth = 0; minHeight = 0
            background = roundedBg(Color.parseColor("#80000000"), 22)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            stateListAnimator = null
            visibility = View.GONE
            setOnClickListener { toggleTorch() }
            layoutParams = FrameLayout.LayoutParams(wrap, wrap).apply {
                gravity = Gravity.TOP or Gravity.END
                topMargin = dp(22); marginEnd = dp(14)
            }
        }
        root.addView(torchBtn)
        return root
    }

    private fun roundedBg(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radiusDp).toFloat()
    }

    private fun toggleTorch() {
        val cam = camera ?: return
        if (!cam.cameraInfo.hasFlashUnit()) return
        torchOn = !torchOn
        cam.cameraControl.enableTorch(torchOn)
        torchBtn.text = if (torchOn) "🔦  Luz on" else "🔦  Luz"
        torchBtn.background = roundedBg(
            if (torchOn) Color.parseColor("#E022C55E") else Color.parseColor("#80000000"), 22)
        torchBtn.setTextColor(if (torchOn) Color.parseColor("#0f1419") else Color.WHITE)
    }

    private fun row(label: String, parent: LinearLayout): TextView {
        val tv = TextView(this).apply {
            text = "$label:  …"
            setTextColor(Color.parseColor("#9fb0bf"))
            textSize = 16f
            setPadding(0, dp(5), 0, dp(5))
        }
        parent.addView(tv)
        return tv
    }

    // ---- Camara ------------------------------------------------------------

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val cp = try { future.get() } catch (e: Exception) { fail(); return@addListener }
            provider = cp
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build().also { it.setAnalyzer(exec, ::analyze) }
            try {
                cp.unbindAll()
                camera = cp.bindToLifecycle(
                    this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                torchBtn.visibility =
                    if (camera?.cameraInfo?.hasFlashUnit() == true) View.VISIBLE else View.GONE
            } catch (e: Exception) { fail() }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun fail() {
        Toast.makeText(this, "No se pudo abrir la cámara.", Toast.LENGTH_LONG).show()
        finish()
    }

    @OptIn(ExperimentalGetImage::class)
    private fun analyze(proxy: ImageProxy) {
        if (finished || !busy.compareAndSet(false, true)) { proxy.close(); return }
        val media = proxy.image
        if (media == null) { busy.set(false); proxy.close(); return }
        val img = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
        val t1 = textRec.process(img).addOnSuccessListener { extractText(it.text) }
        val t2 = barcode.process(img).addOnSuccessListener { list ->
            list.forEach { b -> b.rawValue?.let { extractBarcode(it) } }
        }
        Tasks.whenAllComplete(t1, t2).addOnCompleteListener {
            busy.set(false)
            proxy.close()
            refresh()
        }
    }

    // ---- Extraccion de datos ----------------------------------------------

    private fun extractText(text: String) {
        val up = text.uppercase()

        // IP: cuatro octetos 0-255. Preferimos una IP privada (la de la impresora).
        val ipRe = Regex("""\b(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})\b""")
        val ips = ipRe.findAll(up)
            .filter { m -> m.groupValues.drop(1).all { (it.toIntOrNull() ?: 999) in 0..255 } }
            .map { it.value }.toList()
        if (ip == null && ips.isNotEmpty()) {
            ip = ips.firstOrNull {
                it.startsWith("192.168.") || it.startsWith("10.") || it.startsWith("172.")
            } ?: ips.first()
        }

        // Codigo de acceso LAN de la P1S: 8 digitos. Quitamos antes las IPs para no
        // confundir un trozo de IP con el codigo.
        if (access == null) {
            var noIp = up
            ips.forEach { noIp = noIp.replace(it, " ") }
            Regex("""(?<![0-9])\d{8}(?![0-9])""").find(noIp)?.let { access = it.value }
        }

        // Nº de serie Bambu: 13-16 alfanumericos (letras+digitos). P1S empieza por "01S".
        if (serial == null) {
            val cands = Regex("""\b[0-9A-Z]{13,16}\b""").findAll(up).map { it.value }
                .filter { s -> s.any { it.isDigit() } && s.any { c -> c in 'A'..'Z' } }
                .toList()
            serial = cands.firstOrNull { it.startsWith("01S") }
                ?: cands.firstOrNull { it.startsWith("0") }
                ?: cands.firstOrNull()
        }
    }

    private fun extractBarcode(raw: String) {
        val v = raw.trim()
        // 1) JSON {"ip":..,"serial":..,"access":..}
        try {
            val j = JSONObject(v)
            j.optString("ip").takeIf { it.isNotBlank() }?.let { if (ip == null) ip = it }
            j.optString("serial").ifBlank { j.optString("sn") }
                .takeIf { it.isNotBlank() }?.let { if (serial == null) serial = it.uppercase() }
            j.optString("access").ifBlank { j.optString("code") }
                .takeIf { it.isNotBlank() }?.let { if (access == null) access = it }
            return
        } catch (_: Exception) {}
        // 2) clave=valor / clave:valor
        val map = HashMap<String, String>()
        Regex("""(?i)\b(ip|sn|serial|access|accesscode|code)\s*[=:]\s*([^\s&;,]+)""")
            .findAll(v).forEach { map[it.groupValues[1].lowercase()] = it.groupValues[2] }
        if (map.isNotEmpty()) {
            map["ip"]?.let { if (ip == null) ip = it }
            (map["serial"] ?: map["sn"])?.let { if (serial == null) serial = it.uppercase() }
            (map["access"] ?: map["accesscode"] ?: map["code"])?.let { if (access == null) access = it }
            return
        }
        // 3) token suelto
        if (ip == null && Regex("""^(\d{1,3}\.){3}\d{1,3}$""").matches(v)) ip = v
        else if (access == null && Regex("""^\d{8}$""").matches(v)) access = v
    }

    // ---- UI / resultado ----------------------------------------------------

    private fun refresh() = runOnUiThread {
        fun set(tv: TextView, label: String, v: String?) {
            if (v != null) {
                tv.text = "$label:  $v  ✓"
                tv.setTextColor(Color.parseColor("#22c55e"))
            }
        }
        set(rowIp, "IP", ip)
        set(rowSerial, "Nº de serie", serial)
        set(rowAccess, "Código de acceso", access)
        useBtn.isEnabled = ip != null || serial != null || access != null
        if (!finished && ip != null && serial != null && access != null) {
            finished = true
            rowAccess.postDelayed({ deliver() }, 700)
        }
    }

    private fun deliver() {
        if (isFinishing) return
        val data = Intent()
            .putExtra("ip", (ip ?: "").trim())
            .putExtra("serial", (serial ?: "").trim())
            .putExtra("access", (access ?: "").trim())
        setResult(Activity.RESULT_OK, data)
        finish()
    }

    override fun onDestroy() {
        try { provider?.unbindAll() } catch (_: Exception) {}
        exec.shutdown()
        try { textRec.close() } catch (_: Exception) {}
        try { barcode.close() } catch (_: Exception) {}
        super.onDestroy()
    }
}
