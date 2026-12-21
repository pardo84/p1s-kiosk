package com.kiosco.p1s

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/**
 * Navegador integrado para MakerWorld (modelos de Bambu Lab).
 *
 * Se abre desde la pestaña Archivos. Permite buscar y DESCARGAR modelos; los
 * ficheros caen en Descargas del movil. Luego hay que laminarlos (en el PC con
 * Bambu Studio/Orca, o con el servidor de laminado) antes de imprimir.
 *
 * Nota: el boton "Imprimir" de la propia web de MakerWorld usa la nube de Bambu,
 * asi que no funciona en modo LAN. Aqui solo se usa para localizar y bajar modelos.
 */
class MakerWorldActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // Barra superior con boton de cerrar
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xFF161D24.toInt())
            setPadding(32, 24, 32, 24)
        }
        val title = TextView(this).apply {
            text = "MakerWorld"
            setTextColor(0xFFE6EDF3.toInt()); textSize = 16f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val close = TextView(this).apply {
            text = "✕  Cerrar"
            setTextColor(0xFF22C55E.toInt()); textSize = 15f
            setOnClickListener { finish() }
        }
        bar.addView(title); bar.addView(close)

        val web = WebView(this)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            builtInZoomControls = true
            displayZoomControls = false
            userAgentString = userAgentString + " P1SKiosk"
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webViewClient = WebViewClient()

        // Descarga de modelos -> carpeta Descargas
        web.setDownloadListener { url, _, contentDisposition, mimeType, _ ->
            try {
                val req = DownloadManager.Request(Uri.parse(url)).apply {
                    setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS,
                        android.webkit.URLUtil.guessFileName(url, contentDisposition, mimeType))
                }
                (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
                Toast.makeText(this, "Descargando modelo…", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this, "No se pudo descargar: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }

        web.loadUrl("https://makerworld.com/es")

        root.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(web, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }
}
