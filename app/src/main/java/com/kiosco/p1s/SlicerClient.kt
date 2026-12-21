package com.kiosco.p1s

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Modulo de laminado.
 *
 * Laminar (slicing) en el propio movil es la pieza mas pesada del proyecto. Dos rutas:
 *
 *  A) SERVIDOR DE LAMINADO LOCAL (recomendada, implementada aqui):
 *     tu PC en la misma red wifi ejecuta un servicio con Orca/Cura (o CuraEngine).
 *     La app le envia el modelo (STL/3MF) + perfil, y recibe el .gcode.3mf laminado,
 *     que luego sube a la impresora por FTP y lanza con MQTT. El A78 no suda y
 *     tienes toda la potencia y perfiles del PC.
 *
 *  B) MOTOR EMBEBIDO (CuraEngine via NDK) — fase posterior:
 *     compilar CuraEngine para Android (arm64) e invocarlo en local. Funciona para
 *     piezas simples; lento y con menos opciones en modelos grandes. Queda como TODO
 *     (requiere toolchain NDK y perfiles de maquina de la P1S).
 *
 * Este cliente implementa la ruta A contra un endpoint HTTP sencillo:
 *     POST {server}/slice   (multipart: file + profile)  ->  devuelve bytes del gcode.3mf
 */
class SlicerClient(private val serverBaseUrl: String) {

    suspend fun slice(modelBytes: ByteArray, modelName: String, profile: String): Result<ByteArray> =
        withContext(Dispatchers.IO) {
            if (serverBaseUrl.isBlank()) {
                return@withContext Result.failure(
                    Exception("No hay servidor de laminado configurado. Añade la URL de tu PC con Orca/Cura.")
                )
            }
            try {
                val boundary = "----p1s" + System.currentTimeMillis()
                val conn = (URL("$serverBaseUrl/slice").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 10_000
                    readTimeout = 180_000   // laminar puede tardar
                    setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                }
                BufferedOutputStream(conn.outputStream).use { out ->
                    fun w(s: String) = out.write(s.toByteArray())
                    w("--$boundary\r\n")
                    w("Content-Disposition: form-data; name=\"profile\"\r\n\r\n$profile\r\n")
                    w("--$boundary\r\n")
                    w("Content-Disposition: form-data; name=\"file\"; filename=\"$modelName\"\r\n")
                    w("Content-Type: application/octet-stream\r\n\r\n")
                    out.write(modelBytes); w("\r\n")
                    w("--$boundary--\r\n")
                }
                if (conn.responseCode in 200..299) {
                    Result.success(conn.inputStream.readBytes())
                } else {
                    Result.failure(Exception("El servidor de laminado respondió ${conn.responseCode}"))
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
}
