package com.kiosco.p1s

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import java.security.SecureRandom
import java.security.cert.X509Certificate

/**
 * Cliente de la camara interna de la P1S (vista de la camara en modo LAN).
 *
 * La P1 serie expone la camara en el puerto TCP 6000 sobre TLS con un protocolo
 * propietario: se envia un paquete de autenticacion (usuario "bblp" + codigo de
 * acceso) y la impresora devuelve fotogramas JPEG (cabecera de 16 bytes con el
 * tamano, seguida del JPEG). Refresco tipico ~1-2 img/s (no es video fluido).
 *
 * Fuente: implementaciones de la comunidad (bambu camera). A VERIFICAR contra la
 * impresora real: el formato exacto del paquete de auth puede variar por firmware.
 * Para una imagen fluida y mejor calidad, usar CameraExternal (RTSP/MJPEG).
 */
class CameraClient(
    private val ip: String,
    private val accessCode: String,
    private val serial: String
) {
    /** Emite fotogramas JPEG (ByteArray) segun llegan. */
    fun frames(): Flow<ByteArray> = flow {
        val socket = sslSocket()
        socket.connect(InetSocketAddress(ip, 6000), 5000)
        socket.startHandshake()
        socket.getOutputStream().write(authPacket())
        socket.getOutputStream().flush()

        val input = DataInputStream(socket.getInputStream())
        val header = ByteArray(16)
        while (true) {
            input.readFully(header)
            val size = ByteBuffer.wrap(header, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (size <= 0 || size > 5_000_000) continue
            val jpeg = ByteArray(size)
            input.readFully(jpeg)
            emit(jpeg)
        }
    }.flowOn(Dispatchers.IO)

    /** Paquete de autenticacion de 80 bytes (comunidad). */
    private fun authPacket(): ByteArray {
        val buf = ByteBuffer.allocate(80).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0x40); buf.putInt(0x3000); buf.putInt(0); buf.putInt(0)
        val user = "bblp".toByteArray()
        val code = accessCode.toByteArray()
        buf.put(user); buf.position(16 + 32)   // usuario en offset 16 (32 bytes)
        buf.put(code); buf.position(16 + 32 + 32)
        return buf.array()
    }

    private fun sslSocket(): SSLSocket {
        val tm = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) {}
            override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        })
        val ctx = SSLContext.getInstance("TLS").apply { init(null, tm, SecureRandom()) }
        return ctx.socketFactory.createSocket() as SSLSocket
    }
}
