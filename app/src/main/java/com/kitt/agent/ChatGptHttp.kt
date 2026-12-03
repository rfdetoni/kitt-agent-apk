package com.kitt.agent

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException
import java.net.SocketTimeoutException

internal class LoginFailure(val code: String) : Exception(code)

internal object ChatGptHttp {
    private const val AUTH = "https://auth.openai.com"
    private const val MAX_BYTES = 1024 * 1024

    fun exchange(callback: JSONObject): JSONObject {
        val token = request("TOKEN", "/api/accounts/oauth/token", callback.getString("form"))
        if (token.optString("id_token").isBlank()) throw LoginFailure("TOKEN_ID_MISSING")
        val jwks = request("JWKS", "/.well-known/jwks.json", null)
        return JSONObject().put("client_id", callback.getString("client_id"))
            .put("nonce", callback.getString("nonce")).put("token", token).put("jwks", jwks)
    }

    private fun request(phase: String, path: String, form: String?): JSONObject {
        val conn = URL(AUTH + path).openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            conn.useCaches = false
            conn.setRequestProperty("Accept", "application/json")
            if (form != null) {
                val bytes = form.toByteArray(Charsets.UTF_8)
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use { it.write(bytes) }
            }
            val status = conn.responseCode
            if (status !in 200..299) throw LoginFailure("${phase}_HTTP_${status}")
            val bytes = conn.inputStream.use { stream ->
                val result = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = stream.read(buffer)
                    if (count == -1) break
                    if (count == 0 || result.size() + count > MAX_BYTES)
                        throw LoginFailure("${phase}_INVALID_RESPONSE")
                    result.write(buffer, 0, count)
                }
                result.toByteArray()
            }
            return try { JSONObject(bytes.toString(Charsets.UTF_8)) }
            catch (_: Exception) { throw LoginFailure("${phase}_INVALID_RESPONSE") }
        } catch (e: LoginFailure) {
            throw e
        } catch (_: SSLException) {
            throw LoginFailure("${phase}_TLS")
        } catch (_: SocketTimeoutException) {
            throw LoginFailure("${phase}_TIMEOUT")
        } catch (_: java.io.IOException) {
            throw LoginFailure("${phase}_NETWORK")
        } finally {
            conn.disconnect()
        }
    }
}
