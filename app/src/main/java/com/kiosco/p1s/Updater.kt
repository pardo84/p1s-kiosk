package com.kiosco.p1s

import android.app.Activity
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Environment
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Auto-actualizacion desde las Releases de GitHub.
 *
 * Consulta la ultima Release publicada (API publica de GitHub), compara su
 * version (tag v1.2.3) con la instalada y, si hay una mas nueva, descarga el APK
 * y lanza la instalacion. Requiere que el repositorio sea PUBLICO (para que el
 * APK se descargue sin autenticacion) y que todas las versiones esten firmadas
 * con la MISMA clave (ver signing en build.gradle + release.yml).
 */
class Updater(
    private val activity: Activity,
    private val scope: CoroutineScope,
    private val onInfo: (String) -> Unit
) {
    private val owner = BuildConfig.UPDATE_OWNER
    private val repo = BuildConfig.UPDATE_REPO

    /** Comprueba en segundo plano; si hay versión nueva, pregunta y actualiza. */
    fun checkInBackground(silent: Boolean = true) {
        if (owner.isBlank() || repo.isBlank()) { if (!silent) onInfo("Repositorio de actualizaciones no configurado."); return }
        scope.launch {
            val info = withContext(Dispatchers.IO) { fetchLatest() }
            if (info == null) { if (!silent) onInfo("No se pudo comprobar actualizaciones."); return@launch }
            if (isNewer(info.version, BuildConfig.VERSION_NAME)) {
                promptUpdate(info)
            } else if (!silent) {
                onInfo("Ya tienes la última versión (v${BuildConfig.VERSION_NAME}).")
            }
        }
    }

    private data class Release(val version: String, val apkUrl: String, val notes: String)

    private fun fetchLatest(): Release? {
        return try {
            val conn = (URL("https://api.github.com/repos/$owner/$repo/releases/latest").openConnection() as HttpURLConnection).apply {
                setRequestProperty("Accept", "application/vnd.github+json")
                connectTimeout = 8000; readTimeout = 8000
            }
            if (conn.responseCode != 200) return null
            val j = JSONObject(conn.inputStream.bufferedReader().readText())
            val tag = j.optString("tag_name").removePrefix("v")
            val notes = j.optString("body", "")
            val assets = j.optJSONArray("assets") ?: return null
            var apk = ""
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(".apk")) { apk = a.optString("browser_download_url"); break }
            }
            if (tag.isBlank() || apk.isBlank()) null else Release(tag, apk, notes)
        } catch (e: Exception) { null }
    }

    /** Compara versiones tipo "1.2.3". Devuelve true si remota > local. */
    private fun isNewer(remote: String, local: String): Boolean {
        val r = remote.split(".").map { it.toIntOrNull() ?: 0 }
        val l = local.split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(r.size, l.size)) {
            val rv = r.getOrElse(i) { 0 }; val lv = l.getOrElse(i) { 0 }
            if (rv != lv) return rv > lv
        }
        return false
    }

    private fun promptUpdate(info: Release) {
        androidx.appcompat.app.AlertDialog.Builder(activity)
            .setTitle("Nueva versión v${info.version}")
            .setMessage((if (info.notes.isNotBlank()) info.notes + "\n\n" else "") + "¿Descargar e instalar ahora?")
            .setPositiveButton("Actualizar") { _, _ -> download(info.apkUrl) }
            .setNegativeButton("Ahora no", null)
            .show()
    }

    private fun download(url: String) {
        onInfo("Descargando actualización…")
        val dest = File(activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "update.apk")
        if (dest.exists()) dest.delete()
        val dm = activity.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val req = DownloadManager.Request(Uri.parse(url))
            .setTitle("Bambu Dashboard — actualización")
            .setDestinationUri(Uri.fromFile(dest))
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
        val id = dm.enqueue(req)
        activity.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (i.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1) == id) {
                    try { activity.unregisterReceiver(this) } catch (_: Exception) {}
                    install(dest)
                }
            }
        }, IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE), if (android.os.Build.VERSION.SDK_INT >= 33) Context.RECEIVER_EXPORTED else 0)
    }

    private fun install(file: File) {
        try {
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
            }
            activity.startActivity(intent)
        } catch (e: Exception) {
            onInfo("No se pudo instalar: ${e.message}")
        }
    }
}
