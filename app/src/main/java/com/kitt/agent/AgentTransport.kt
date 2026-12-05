package com.kitt.agent

import com.chaquo.python.PyObject
import org.json.JSONObject
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URL
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection

internal interface AgentTransport {
    fun send(frame: String)
    fun pollBatch(): List<String>
    fun alive(): Boolean
    fun stop()
}

internal class PythonTransport(private val delegate: PyObject) : AgentTransport {
    override fun send(frame: String) { delegate.callAttr("send", frame) }
    override fun pollBatch(): List<String> {
        val frames = JSONArray(delegate.callAttr("poll_batch").toString())
        return List(frames.length()) { frames.getString(it) }
    }
    override fun alive(): Boolean = delegate.callAttr("alive").toBoolean()
    override fun stop() { delegate.callAttr("stop") }
}

internal class RemoteAcpTransport(endpoint: String, token: String) : AgentTransport {
    private val base = endpoint.trimEnd('/')
    private val stopped = AtomicBoolean(false)
    private val input = ArrayBlockingQueue<String>(32)
    private val output = ArrayBlockingQueue<String>(64)
    private val worker: Thread

    init {
        val uri = URI(base)
        require(uri.scheme == "https" && !uri.host.isNullOrBlank() &&
            uri.userInfo == null && uri.query == null && uri.fragment == null)
        require(token.length >= 32 && token.none { it.isWhitespace() })
        worker = Thread({ run(token) }, "kitt-remote-acp").apply { isDaemon = true; start() }
    }

    override fun send(frame: String) {
        check(!stopped.get() && worker.isAlive)
        require(frame.toByteArray(Charsets.UTF_8).size <= 256 * 1024)
        check(input.offer(frame)) { "ACP queue full" }
    }

    override fun pollBatch(): List<String> {
        val first = output.poll(250, TimeUnit.MILLISECONDS) ?: return emptyList()
        val frames = ArrayList<String>(64)
        frames.add(first)
        output.drainTo(frames, 63)
        return frames
    }
    override fun alive(): Boolean = worker.isAlive
    override fun stop() { stopped.set(true) }

    private fun event(frame: JSONObject) {
        check(output.offer(frame.toString(), 5, TimeUnit.SECONDS)) { "ACP output queue full" }
    }

    private fun run(token: String) {
        var sessionPath: String? = null
        try {
            val opened = request("POST", "/acp/session", token, "{}")
            val id = opened.getString("id")
            require(id.matches(Regex("[a-f0-9]{48}")))
            val activePath = "/acp/session/$id"
            sessionPath = activePath
            event(JSONObject().put("method", "mobile/ready").put("params",
                JSONObject().put("cwd", opened.getString("cwd"))))
            while (!stopped.get()) {
                for (i in 0 until 16) {
                    if (stopped.get()) break
                    val next = input.poll() ?: break
                    request("POST", activePath, token, next)
                }
                if (stopped.get()) break
                val batch = request("GET", activePath, token)
                val frames = batch.getJSONArray("frames")
                for (i in 0 until frames.length()) event(frames.getJSONObject(i))
                if (!batch.getBoolean("alive")) break
                // A gateway which returns immediately must not create a tight request loop.
                if (frames.length() == 0 && input.isEmpty()) Thread.sleep(250)
            }
        } catch (e: Exception) {
            if (!stopped.get()) output.offer(JSONObject().put("method", "mobile/error")
                .put("params", JSONObject().put("phase", "Antigravity ACP")
                    .put("message", if (e is RemoteFailure) e.code else e.javaClass.simpleName)
                    .put("details", Diagnostics.redact(Diagnostics.exception(e), listOf(token)))).toString())
        } finally {
            sessionPath?.let { runCatching { request("DELETE", it, token) } }
            stopped.set(true)
        }
    }

    private class RemoteFailure(val code: String) : Exception(code)

    private fun request(method: String, path: String, token: String, body: String? = null): JSONObject {
        val conn = URL(base + path).openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 5000
            conn.readTimeout = 7000
            conn.useCaches = false
            conn.requestMethod = method
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Accept", "application/json")
            if (body != null) {
                val bytes = body.toByteArray(Charsets.UTF_8)
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use { it.write(bytes) }
            }
            val status = conn.responseCode
            if (status !in 200..299) throw RemoteFailure("ACP_HTTP_$status")
            val buffer = ByteArray(8192)
            val data = ByteArrayOutputStream()
            conn.inputStream.use { stream ->
                while (true) {
                    val count = stream.read(buffer)
                    if (count == -1) break
                    check(count > 0 && data.size() + count <= 4 * 1024 * 1024)
                    data.write(buffer, 0, count)
                }
            }
            return JSONObject(data.toString(Charsets.UTF_8.name()))
        } finally {
            conn.disconnect()
        }
    }
}
