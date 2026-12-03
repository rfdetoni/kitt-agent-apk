package com.kitt.agent

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class ChatMessage(val role: String, val text: String)
data class ProviderOption(val id: String, val name: String, val endpoint: String, val editable: Boolean, val requiresKey: Boolean)

class AgentViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("agent", 0)
    private val workspaceFiles = WorkspaceFiles(File(app.filesDir, "agent/workspace"))
    var providers by mutableStateOf(listOf<ProviderOption>())
        private set
    var providerId by mutableStateOf(prefs.getString("provider", "openai").orEmpty())
        private set
    val provider: ProviderOption? get() = providers.firstOrNull { it.id == providerId }
    var endpoint by mutableStateOf(prefs.getString("endpoint", "").orEmpty())
    var discoveredModels by mutableStateOf(listOf<String>())
        private set
    var discovering by mutableStateOf(false)
        private set
    var model by mutableStateOf(prefs.getString("model", "").orEmpty())
    var key by mutableStateOf("")
    var messages by mutableStateOf(listOf<ChatMessage>())
        private set
    var status by mutableStateOf("Desconectado")
        private set
    var connected by mutableStateOf(false)
        private set
    var starting by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    private var bridge: PyObject? = null
    private var reader: Job? = null
    private var session: String? = null
    private var cwd = ""
    private var promptId = 10
    private var activePromptId: Int? = null
    private var loading = false
    var imports by mutableStateOf(listOf<ImportedFile>())
        private set
    var importing by mutableStateOf(false)
        private set
    var importStatus by mutableStateOf("")
        private set
    var preview by mutableStateOf<Pair<String, String>?>(null)
        private set

    private fun python(): Python {
        val app = getApplication<Application>()
        synchronized(Python::class.java) {
            if (!Python.isStarted()) Python.start(AndroidPlatform(app))
        }
        return Python.getInstance()
    }

    init {
        viewModelScope.launch {
            try {
                val raw = withContext(Dispatchers.IO) {
                    python().getModule("mobile_providers").callAttr("provider_options").toString()
                }
                val array = JSONArray(raw)
                providers = (0 until array.length()).map { i ->
                    val item = array.getJSONObject(i)
                    ProviderOption(item.getString("id"), item.getString("name"),
                        item.getString("endpoint"), item.getBoolean("editable"),
                        item.getBoolean("requires_key"))
                }
                val selected = provider ?: providers.first()
                providerId = selected.id
                if (!selected.editable) endpoint = selected.endpoint
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                status = "Falha ao carregar catálogo de provedores."
            }
        }
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { workspaceFiles.list() } }
                .onSuccess { imports = it }
                .onFailure { importStatus = "Workspace indisponível." }
        }
    }

    fun importFiles(uris: List<Uri>) {
        if (starting || connected || importing || uris.isEmpty()) return
        importing = true
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    var accepted = 0
                    val failures = mutableListOf<String>()
                    for (uri in uris.take(WorkspaceFiles.MAX_FILES)) {
                        try {
                            workspaceFiles.import(getApplication<Application>().contentResolver, uri)
                            accepted++
                        } catch (e: Exception) {
                            // Do not show provider URIs or paths from exception messages.
                            failures.add(if (e is IllegalArgumentException) "Nome, formato, tamanho ou limite inválido." else "Não foi possível importar um documento.")
                        }
                    }
                    Triple(accepted, failures, workspaceFiles.list())
                }
                imports = result.third
                importStatus = "${result.first} arquivo(s) importado(s)." +
                    if (result.second.isNotEmpty()) " ${result.second.size} recusado(s): ${result.second.first()}" else ""
                if (uris.size > WorkspaceFiles.MAX_FILES) importStatus += " Seleção limitada a 64 arquivos."
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                importStatus = "Falha ao acessar o workspace."
            } finally {
                importing = false
            }
        }
    }

    fun previewFile(name: String) {
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { workspaceFiles.preview(name) } }
                .onSuccess { preview = name to it }
                .onFailure { importStatus = "Não foi possível visualizar a cópia." }
        }
    }

    fun closePreview() { preview = null }

    fun removeImport(name: String) {
        if (starting || connected || importing) return
        importing = true
        viewModelScope.launch {
            try {
                imports = withContext(Dispatchers.IO) {
                    workspaceFiles.remove(name)
                    workspaceFiles.list()
                }
                importStatus = "Cópia removida. O original não foi alterado."
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                importStatus = "Não foi possível remover a cópia."
            } finally {
                importing = false
            }
        }
    }

    fun chooseProvider(id: String) {
        if (starting || connected || discovering) return
        val selected = providers.firstOrNull { it.id == id } ?: return
        if (id == providerId) return
        providerId = id
        endpoint = selected.endpoint
        model = ""
        key = ""
        discoveredModels = emptyList()
        status = "Provedor selecionado"
    }

    fun changeEndpoint(value: String) {
        endpoint = value
        discoveredModels = emptyList()
        // A credential entered for an earlier origin must not follow a URL edit.
        key = ""
    }

    fun discoverModels() {
        val selected = provider ?: return
        if (starting || connected || discovering || endpoint.isBlank() ||
            (selected.requiresKey && key.isBlank())) return
        val target = endpoint.trim()
        val secret = key
        discovering = true
        discoveredModels = emptyList()
        viewModelScope.launch {
            try {
                val raw = withContext(Dispatchers.IO) {
                    python().getModule("mobile_providers").callAttr(
                        "discover", selected.id, target, secret
                    ).toString()
                }
                val result = JSONObject(raw)
                val models = result.getJSONArray("models")
                discoveredModels = (0 until models.length()).map { models.getJSONObject(it).getString("id") }
                    .distinct()
                status = if (discoveredModels.isNotEmpty()) "${discoveredModels.size} modelos encontrados"
                    else "Descoberta: " + result.getString("status")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                status = "Não foi possível consultar os modelos."
            } finally {
                discovering = false
            }
        }
    }

    fun connect() {
        val selected = provider ?: return
        if (starting || bridge != null || importing || discovering || model.isBlank() ||
            (selected.requiresKey && key.isBlank())) return
        val uri = runCatching { java.net.URI(endpoint.trim()) }.getOrNull()
        if (uri?.scheme != "https" || uri.host.isNullOrBlank() ||
            uri.userInfo != null || uri.query != null || uri.fragment != null) {
            status = "Informe um endpoint HTTPS válido."
            return
        }
        val selectedEndpoint = endpoint.trim().trimEnd('/')
        val selectedModel = model.trim()
        val secret = key
        key = ""
        starting = true
        messages = emptyList()
        status = "Inicializando KITT..."
        reader = viewModelScope.launch {
            try {
                // Publish the handle before cancellation can discard the result of startup.
                val active = withContext(kotlinx.coroutines.NonCancellable) {
                    val created = withContext(Dispatchers.IO) {
                        val app = getApplication<Application>()
                        python().getModule("mobile_bridge").callAttr(
                            "connect", File(app.filesDir, "agent").absolutePath,
                            selected.id, selectedEndpoint, selectedModel, secret
                        )
                    }
                    bridge = created
                    created
                }
                // Never replay conversation history to a different provider or origin.
                if (prefs.getString("provider", "openai") != selected.id ||
                    prefs.getString("endpoint", "") != selectedEndpoint) {
                    prefs.edit().remove("session").apply()
                }
                prefs.edit().putString("provider", selected.id).putString("endpoint", selectedEndpoint)
                    .putString("model", selectedModel).apply()
                while (isActive) {
                    val batch = withContext(Dispatchers.IO) {
                        buildList {
                            repeat(64) {
                                val line = active.callAttr("poll").toString()
                                if (line.isEmpty()) return@buildList
                                add(line)
                            }
                        }
                    }
                    batch.forEach { handle(JSONObject(it)) }
                    val alive = withContext(Dispatchers.IO) { active.callAttr("alive").toBoolean() }
                    if (!alive && batch.isEmpty()) break
                    delay(50)
                }
                if (connected || starting) status = "Runtime encerrado."
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Falha do runtime: " + e.javaClass.simpleName
            } finally {
                val active = bridge
                if (active != null) {
                    withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                        runCatching { active.callAttr("stop") }
                        while (active.callAttr("alive").toBoolean()) delay(100)
                    }
                }
                bridge = null
                session = null
                connected = false
                busy = false
                starting = false
                activePromptId = null
                if (status == "Encerrando...") status = "Desconectado"
            }
        }
    }

    private suspend fun emit(frame: JSONObject) {
        val active = bridge ?: return
        withContext(Dispatchers.IO) { active.callAttr("send", frame.toString()) }
    }

    private suspend fun request(id: Int?, method: String, params: JSONObject) {
        val frame = JSONObject().put("jsonrpc", "2.0").put("method", method).put("params", params)
        if (id != null) frame.put("id", id)
        emit(frame)
    }

    private fun add(role: String, text: String) {
        if (text.isEmpty()) return
        val last = messages.lastOrNull()
        if (last?.role == role && role != "status")
            messages = messages.dropLast(1) + last.copy(text = last.text + text)
        else messages = messages + ChatMessage(role, text)
    }

    private suspend fun handle(frame: JSONObject) {
        val params = frame.optJSONObject("params") ?: JSONObject()
        when (frame.optString("method")) {
            "mobile/ready" -> {
                cwd = params.getString("cwd")
                request(1, "initialize", JSONObject().put("protocolVersion", 1))
                return
            }
            "mobile/error" -> {
                status = "Erro ao iniciar KITT: " + params.optString("message")
                starting = false
                return
            }
            "session/update" -> {
                val update = params.optJSONObject("update") ?: return
                when (update.optString("sessionUpdate")) {
                    "agent_message_chunk" -> add("KITT", update.optJSONObject("content")?.optString("text").orEmpty())
                    "user_message_chunk" -> if (loading) add("Você", update.optJSONObject("content")?.optString("text").orEmpty())
                    "tool_call" -> add("status", "Ferramenta: " + update.optString("title"))
                    "tool_call_update" -> add("status", "Ferramenta: " + update.optString("status"))
                }
                return
            }
            "session/request_permission" -> {
                // P0 deliberately does not grant mutations or shell execution.
                add("status", "Ação bloqueada no perfil Android de leitura: " +
                    (params.optJSONObject("toolCall")?.optString("title") ?: "ferramenta"))
                emit(JSONObject().put("jsonrpc", "2.0").put("id", frame.get("id"))
                    .put("result", JSONObject().put("outcome", JSONObject()
                        .put("outcome", "selected").put("optionId", "reject-once"))))
                return
            }
        }
        val id = frame.optInt("id", -1)
        val error = frame.optJSONObject("error")
        val result = frame.optJSONObject("result") ?: JSONObject()
        if (id == 1 && error == null) {
            val saved = prefs.getString("session", null)
            loading = saved != null
            val body = JSONObject().put("cwd", cwd).put("mcpServers", JSONArray())
            if (saved != null) body.put("sessionId", saved)
            request(2, if (loading) "session/load" else "session/new", body)
        } else if (id == 2) {
            if (error != null && loading) {
                loading = false
                messages = emptyList()
                prefs.edit().remove("session").apply()
                request(2, "session/new", JSONObject().put("cwd", cwd).put("mcpServers", JSONArray()))
                return
            }
            if (error != null) {
                status = "Não foi possível abrir sessão."
                bridge?.callAttr("stop")
                return
            }
            session = if (loading) prefs.getString("session", null) else result.optString("sessionId")
            loading = false
            if (session.isNullOrBlank()) {
                status = "Sessão inválida."
                bridge?.callAttr("stop")
                return
            }
            prefs.edit().putString("session", session).apply()
            connected = true
            starting = false
            status = "KITT local • leitura"
        } else if (id == activePromptId) {
            busy = false
            activePromptId = null
            if (error != null) add("status", "Erro: " + error.optString("message"))
            else if (result.optString("stopReason") != "end_turn")
                add("status", "Turno: " + result.optString("stopReason"))
            status = "KITT local • leitura"
        } else if (error != null) {
            status = "Erro de protocolo: " + error.optString("message")
            bridge?.callAttr("stop")
        }
    }

    fun send(text: String) {
        val id = session ?: return
        if (!connected || busy || text.isBlank() || text.toByteArray().size > 65536) return
        busy = true
        status = "Processando..."
        messages = messages + ChatMessage("Você", text)
        val requestId = ++promptId
        activePromptId = requestId
        viewModelScope.launch {
            try {
                request(requestId, "session/prompt", JSONObject().put("sessionId", id)
                    .put("prompt", JSONArray().put(JSONObject().put("type", "text").put("text", text))))
            } catch (e: Exception) {
                activePromptId = null
                busy = false
                status = "Falha ao enviar."
            }
        }
    }

    fun cancel() {
        val id = session ?: return
        viewModelScope.launch {
            runCatching { request(null, "session/cancel", JSONObject().put("sessionId", id)) }
                .onFailure { status = "Falha ao cancelar." }
        }
    }

    fun disconnect() {
        status = "Encerrando..."
        connected = false
        starting = true
        reader?.cancel()
    }

    fun newSession() {
        if (!connected || busy) return
        viewModelScope.launch {
            loading = false
            connected = false
            starting = true
            messages = emptyList()
            prefs.edit().remove("session").apply()
            request(2, "session/new", JSONObject().put("cwd", cwd).put("mcpServers", JSONArray()))
        }
    }
}
