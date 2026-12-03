package com.kitt.agent

import org.json.JSONObject
import org.json.JSONArray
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

    fun models(accessToken: String): JSONObject {
        val body = request("MODELS", "/v1/models", null, accessToken)
        val catalog = body.optJSONArray("models") ?: throw LoginFailure("MODELS_INVALID_CATALOG")
        val visible = JSONArray()
        for (i in 0 until minOf(catalog.length(), 500)) {
            val entry = catalog.optJSONObject(i) ?: continue
            if (entry.optString("visibility") != "list") continue
            val slug = entry.optString("slug")
            if (slug.isBlank()) continue
            visible.put(JSONObject().put("id", slug).put("name", entry.optString("display_name", slug)))
        }
        return JSONObject().put("status", if (visible.length() > 0) "SUCCESS" else "NO_MODELS")
            .put("models", visible)
    }

    private fun request(phase: String, path: String, form: String?, accessToken: String? = null): JSONObject {
        val origin = if (phase == "MODELS") "https://api.openai.com" else AUTH
        val conn = URL(origin + path).openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            conn.useCaches = false
            conn.setRequestProperty("Accept", "application/json")
            if (accessToken != null) conn.setRequestProperty("Authorization", "Bearer " + accessToken)
            if (form != null) {
                val bytes = form.toByteArray(Charsets.UTF_8)
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use { it.write(bytes) }
            }
            val status = conn.responseCode
            if (status !in 200..299) {
                val code = runCatching {
                    val body = conn.errorStream?.use { stream ->
                        val buffer = ByteArray(8192)
                        val count = stream.read(buffer)
                        if (count > 0) String(buffer, 0, count, Charsets.UTF_8) else ""
                    }.orEmpty()
                    val json = JSONObject(body)
                    val value = json.optJSONObject("error")?.optString("code")
                        ?: json.optString("error")
                    value.takeIf { it.matches(Regex("[a-zA-Z0-9_]{1,96}")) }
                }.getOrNull()
                throw LoginFailure("${phase}_HTTP_${status}" + (code?.let { "_$it" } ?: ""))
            }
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
