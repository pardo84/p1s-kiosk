package com.kiosco.p1s

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPReply
import org.apache.commons.net.ftp.FTPSClient
import java.io.InputStream
import java.security.cert.X509Certificate
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Sube ficheros ya laminados (.3mf / .gcode.3mf) a la P1S por FTPS.
 *
 *   host = IP de la impresora
 *   port = 990 (FTPS implicito, TLS)
 *   user = "bblp"
 *   pass = codigo de acceso LAN
 *
 * Tras subir, se lanza la impresion con BambuMqtt.printFile(nombre).
 * NOTA: a verificar contra la impresora real (modo de datos, PBSZ/PROT).
 */
class FtpUploader(
    private val ip: String,
    private val accessCode: String
) {
    suspend fun upload(fileName: String, data: InputStream): Result<Unit> = withContext(Dispatchers.IO) {
        val ftp = FTPSClient(true)   // true = TLS implicito (puerto 990)
        ftp.setTrustManager(trustAll())
        try {
            ftp.connect(ip, 990)
            if (!FTPReply.isPositiveCompletion(ftp.replyCode)) {
                ftp.disconnect(); return@withContext Result.failure(Exception("FTP rechazado: ${ftp.replyCode}"))
            }
            if (!ftp.login("bblp", accessCode)) {
                ftp.disconnect(); return@withContext Result.failure(Exception("Login FTP incorrecto"))
            }
            ftp.execPBSZ(0)
            ftp.execPROT("P")
            ftp.enterLocalPassiveMode()
            ftp.setFileType(FTP.BINARY_FILE_TYPE)
            val ok = ftp.storeFile(fileName, data)
            ftp.logout()
            ftp.disconnect()
            if (ok) Result.success(Unit) else Result.failure(Exception("No se pudo guardar el fichero"))
        } catch (e: Exception) {
            try { ftp.disconnect() } catch (_: Exception) {}
            Result.failure(e)
        }
    }

    private fun trustAll(): X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
    }
}
