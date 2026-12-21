package com.kiosco.p1s

import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * Cliente de la API en la nube de Bambu Lab (control remoto, modo "Nube").
 *
 * Flujo (segun implementaciones de la comunidad: pybambu / bambulabs_api):
 *   1) POST /v1/user-service/user/login  {account, password}
 *        - Si devuelve accessToken  -> sesion iniciada.
 *        - Si loginType == verifyCode -> hace falta un codigo que Bambu envia al correo.
 *        - Si loginType == tfa        -> codigo de la app de autenticacion (2FA).
 *   2) POST /v1/user-service/user/sendemail/code {email, type:"codeLogin"}  (dispara el email)
 *   3) POST /v1/user-service/user/login  {account, code}  -> accessToken
 *   4) GET  /v1/iot-service/api/user/bind  (Bearer token) -> impresoras de la cuenta
 *
 * El accessToken es un JWT; su campo "username" (u_<id>) es el usuario del MQTT en nube,
 * y el propio token es la contrasena. El broker es us/cn.mqtt.bambulab.com:8883.
 *
 * Toda la red se hace sobre HTTPS con CA valida (certificado real de Bambu). Esta clase
 * no toca disco ni UI: devuelve resultados y el llamador decide.
 */
class BambuCloud {

    sealed class LoginResult {
        /** Sesion iniciada: token JWT y usuario MQTT (u_<id>). */
        data class Success(val token: String, val mqttUser: String) : LoginResult()
        /** Falta un segundo factor. kind = "verifyCode" (email) o "tfa" (app). */
        data class NeedCode(val kind: String, val tfaKey: String) : LoginResult()
        data class Error(val msg: String) : LoginResult()
    }

    private data class Resp(val code: Int, val body: String, val cookies: List<String>)

    // ---- Hosts por region --------------------------------------------------

    private fun apiBase(region: String) =
        if (region == "china") "https://api.bambulab.cn" else "https://api.bambulab.com"

    private fun siteBase(region: String) =
        if (region == "china") "https://bambulab.cn" else "https://bambulab.com"

    fun mqttHost(region: String) =
        if (region == "china") "cn.mqtt.bambulab.com" else "us.mqtt.bambulab.com"

    // ---- Login -------------------------------------------------------------

    /** Primer intento: correo + contrasena. */
    fun login(region: String, account: String, password: String): LoginResult {
        val body = JSONObject().put("account", account).put("password", password)
        return parseLogin(region, postJson("${apiBase(region)}/v1/user-service/user/login", body, null))
    }

    /** Segundo paso para cuentas con verificacion por correo: reenvia el codigo. */
    fun sendVerifyCode(region: String, account: String) {
        try {
            val body = JSONObject().put("email", account).put("type", "codeLogin")
            postJson("${apiBase(region)}/v1/user-service/user/sendemail/code", body, null)
        } catch (e: Exception) { Log.w(TAG, "sendVerifyCode", e) }
    }

    /** Inicia sesion con el codigo recibido por correo. */
    fun loginWithCode(region: String, account: String, code: String): LoginResult {
        val body = JSONObject().put("account", account).put("code", code)
        return parseLogin(region, postJson("${apiBase(region)}/v1/user-service/user/login", body, null))
    }

    /** Inicia sesion con el codigo de la app de autenticacion (2FA). */
    fun loginWithTfa(region: String, tfaKey: String, code: String): LoginResult {
        return try {
            val body = JSONObject().put("tfaKey", tfaKey).put("tfaCode", code)
            val r = postJson("${siteBase(region)}/api/sign-in/tfa", body, null)
            // El token llega en una cookie Set-Cookie: token=...
            val token = r.cookies.firstNotNullOfOrNull { c ->
                Regex("""(?:^|;\s*)token=([^;]+)""").find(c)?.groupValues?.get(1)
            } ?: JSONObject(runCatching { r.body }.getOrDefault("{}")).optString("accessToken", "")
            if (token.isNotBlank()) LoginResult.Success(token, mqttUserFromToken(token))
            else LoginResult.Error("Código 2FA no válido")
        } catch (e: Exception) {
            LoginResult.Error(friendly(e))
        }
    }

    private fun parseLogin(region: String, r: Resp): LoginResult {
        return try {
            val j = if (r.body.isNotBlank()) JSONObject(r.body) else JSONObject()
            val token = j.optString("accessToken", "")
            if (token.isNotBlank()) return LoginResult.Success(token, mqttUserFromToken(token))
            when (j.optString("loginType", "")) {
                "verifyCode" -> LoginResult.NeedCode("verifyCode", "")
                "tfa", "mfa" -> LoginResult.NeedCode("tfa", j.optString("tfaKey", ""))
                else -> {
                    val msg = j.optString("error").ifBlank { j.optString("message") }
                        .ifBlank { if (r.code >= 400) "Correo o contraseña incorrectos" else "No se pudo iniciar sesión" }
                    LoginResult.Error(msg)
                }
            }
        } catch (e: Exception) {
            LoginResult.Error("Respuesta inesperada del servidor de Bambu")
        }
    }

    // ---- Impresoras de la cuenta ------------------------------------------

    /** Devuelve el array de dispositivos vinculados (dev_id = nº de serie, name, online…). */
    fun bindList(region: String, token: String): JSONArray {
        val r = getJson("${apiBase(region)}/v1/iot-service/api/user/bind", token)
        return try { JSONObject(r.body).optJSONArray("devices") ?: JSONArray() }
        catch (e: Exception) { JSONArray() }
    }

    // ---- Utilidades --------------------------------------------------------

    /** El usuario del MQTT en nube es el campo "username" del JWT (u_<id>). */
    fun mqttUserFromToken(token: String): String = try {
        val parts = token.split(".")
        if (parts.size < 2) "" else {
            // El payload del JWT es base64url: lo pasamos a base64 estandar y rellenamos.
            var p = parts[1].trim().replace('-', '+').replace('_', '/')
            while (p.length % 4 != 0) p += "="
            val payload = String(Base64.decode(p, Base64.NO_WRAP))
            val j = JSONObject(payload)
            val u = j.optString("username", "")
            if (u.isNotBlank()) u else {
                val uid = j.optString("uid").ifBlank { j.optString("userId") }.ifBlank { j.optString("sub") }
                when {
                    uid.isBlank() -> ""
                    uid.startsWith("u_") -> uid
                    else -> "u_$uid"
                }
            }
        }
    } catch (e: Exception) { "" }

    /**
     * El token ya NO trae el usuario MQTT. Hay que pedir el perfil y usar su "uid"
     * numerico con el prefijo "u_" (documentado en OpenBambuAPI / Bambu-Lab-Cloud-API).
     */
    fun fetchMqttUser(region: String, token: String): String = try {
        val r = getJson("${apiBase(region)}/v1/design-user-service/my/preference", token)
        val uid = JSONObject(r.body).optString("uid")
        when {
            uid.isBlank() -> ""
            uid.startsWith("u_") -> uid
            else -> "u_$uid"
        }
    } catch (e: Exception) { "" }

    private fun postJson(urlStr: String, body: JSONObject, bearer: String?): Resp {
        val conn = (URL(urlStr).openConnection() as HttpsURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 12000; readTimeout = 15000; doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "BambuDashboard/1.0")
            bearer?.let { setRequestProperty("Authorization", "Bearer $it") }
        }
        return try {
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            readResp(conn)
        } finally { conn.disconnect() }
    }

    private fun getJson(urlStr: String, bearer: String?): Resp {
        val conn = (URL(urlStr).openConnection() as HttpsURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 12000; readTimeout = 15000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "BambuDashboard/1.0")
            bearer?.let { setRequestProperty("Authorization", "Bearer $it") }
        }
        return try { readResp(conn) } finally { conn.disconnect() }
    }

    private fun readResp(conn: HttpsURLConnection): Resp {
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() } ?: ""
        val cookies = conn.headerFields["Set-Cookie"] ?: emptyList()
        // Diagnostico: ultima respuesta (sin token) para poder verla en pantalla.
        diag = "${conn.requestMethod} ${conn.url.path} → HTTP $code: ${text.take(180)}"
        return Resp(code, text, cookies)
    }

    /** Ultima respuesta del servidor (para diagnostico en la app). */
    @Volatile var diag: String = ""
        private set

    private fun friendly(e: Exception): String = when (e) {
        is java.net.UnknownHostException -> "Sin conexión a internet"
        is java.net.SocketTimeoutException -> "El servidor de Bambu no responde"
        else -> e.message ?: "Error de red"
    }

    companion object { private const val TAG = "BambuCloud" }
}
