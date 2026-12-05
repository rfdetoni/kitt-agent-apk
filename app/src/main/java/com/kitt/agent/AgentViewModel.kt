package com.kitt.agent

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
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

data class ChatMessage(val role: String, val text: String, val id: Long)
data class FileApproval(val id: String, val path: String, val content: String, val diff: PreviewDiff? = null, val comparison: String = "Comparando com a cópia local…", val change: String = "V", val comparisonReady: Boolean = false)
data class SlashOption(val command: String, val description: String, val insertion: String)
data class ProviderOption(val id: String, val name: String, val endpoint: String, val editable: Boolean, val requiresKey: Boolean)

class AgentViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("agent", 0)
    private val projectStore = ProjectStore(app)
    var projects by mutableStateOf(projectStore.list())
        private set
    var activeProject by mutableStateOf(projectStore.current())
        private set
    var projectStatus by mutableStateOf("")
        private set
    val canChangeProject: Boolean get() = !connected && !starting && !importing && !signingIn && !discovering && !browseBusy
    private val workspaceFiles get() = WorkspaceFiles(projectStore.root(activeProject).resolve("workspace"))
    private val sessionPrefKey get() = "session." + activeProject.id
    var slashOptions by mutableStateOf(listOf<SlashOption>())
        private set
    var turnMode by mutableStateOf("auto")
        private set

    fun selectTurnMode(mode: String) {
        if (!busy && !remoteAgent && mode in setOf("auto", "ask", "code")) turnMode = mode
    }
    var providers by mutableStateOf(listOf<ProviderOption>())
        private set
    var providerId by mutableStateOf(prefs.getString("provider", "openai").orEmpty())
        private set
    val provider: ProviderOption? get() = providers.firstOrNull { it.id == providerId }
    var endpoint by mutableStateOf(prefs.getString("endpoint", "").orEmpty())
    var modelNames by mutableStateOf(mapOf<String, String>())
        private set
    var discoveredModels by mutableStateOf(listOf<String>())
        private set
    var discovering by mutableStateOf(false)
        private set
    var model by mutableStateOf(prefs.getString("model", "").orEmpty())
    var key by mutableStateOf("")
    var signingIn by mutableStateOf(false)
        private set
    var accountReady by mutableStateOf(false)
        private set
    private var chatGptSession: ChatGptSession? = null
    private var loginAttempt: PyObject? = null
    private var loginCancelled = false
    val hasCredential: Boolean get() = if (providerId == "chatgpt-account") accountReady else
        (provider?.requiresKey != true || key.isNotBlank())
    private val chatRows = mutableStateListOf<ChatMessage>()
    val messages: List<ChatMessage> get() = chatRows
    private var messageId = 0L
    var omittedMessages by mutableStateOf(0)
        private set
    var status by mutableStateOf("Desconectado")
        private set
    var diagnostic by mutableStateOf<String?>(null)
        private set
    private var activeSecret = ""
    var pendingFileApproval by mutableStateOf<FileApproval?>(null)
        private set
    var usage by mutableStateOf(ProjectUsage())
        private set
    var browseBusy by mutableStateOf(false)
        private set
    var browseError by mutableStateOf("")
        private set
    var treeFolders by mutableStateOf<Map<String, List<WorkspaceEntry>>>(emptyMap())
        private set
    var treeDirty by mutableStateOf(false)
        private set
    private var changesDirty = false
    var fileChanges by mutableStateOf(loadFileChanges(activeProject.id))
        private set
    private val approvedChanges = mutableMapOf<String, String>()
    private val approvedDiffs = mutableMapOf<String, PreviewDiff>()
    var recentDiffs by mutableStateOf<Map<String, PreviewDiff>>(emptyMap())
        private set
    var autonomy by mutableStateOf(prefs.getString("mobile.autonomy", "supervised")?.takeIf { it in setOf("read_only", "supervised", "autonomous") } ?: "supervised")
        private set
    var selectedPlugins by mutableStateOf(prefs.getStringSet("mobile.plugins", emptySet()).orEmpty().intersect(MobilePlugins.keys))
        private set
    var pluginInventory by mutableStateOf<List<MobilePlugin>>(emptyList())
        private set

    fun updateAutonomy(value: String) {
        if (!canChangeProject || value !in setOf("read_only", "supervised", "autonomous")) return
        prefs.edit().putString("mobile.autonomy", value).apply()
        autonomy = value
    }

    fun setPlugin(name: String, selected: Boolean) {
        if (!canChangeProject || name !in MobilePlugins) return
        selectedPlugins = if (selected) selectedPlugins + name else selectedPlugins - name
        prefs.edit().putStringSet("mobile.plugins", selectedPlugins.toSet()).apply()
    }

    private fun loadFileChanges(projectId: String): Map<String, String> {
        val json = runCatching { JSONObject(prefs.getString("changes." + projectId, "{}") ?: "{}") }.getOrElse { JSONObject() }
        return json.keys().asSequence().take(512).filter { WorkspaceFiles.validWorkspacePath(it) }
            .mapNotNull { path -> json.optString(path).takeIf { it in setOf("A", "M", "V") }?.let { path to it } }.toMap()
    }

    private fun recordVerifiedChange(path: String, observedChange: String) {
        val approved = approvedChanges.remove(path)
        val current = when (observedChange) {
            "created" -> "A"
            "modified" -> "M"
            "unchanged" -> "N"
            else -> approved ?: "V"
        }
        val diff = approvedDiffs.remove(path)
        recentDiffs = if (diff == null) recentDiffs - path else
            ((recentDiffs - path) + (path to diff)).entries.toList().takeLast(8).associate { it.toPair() }
        treeDirty = true
        val previous = fileChanges[path]
        val mark = if (previous == "A") "A" else if (current == "N") previous ?: return
            else if (current == "V" && previous != null) previous else current
        fileChanges = ((fileChanges - path) + (path to mark)).entries.toList().takeLast(512).associate { it.toPair() }
        changesDirty = true
    }

    private fun persistChanges() {
        if (!changesDirty) return
        prefs.edit().putString("changes." + activeProject.id, JSONObject(fileChanges).toString()).apply()
        changesDirty = false
    }

    private var exportBytes: ByteArray? = null
    var previewIsWorkspace by mutableStateOf(false)
        private set

    fun clearDiagnostic() { diagnostic = null }

    private fun failure(summary: String, phase: String, detail: String, secret: String = "") {
        val secrets = listOf(key, activeSecret, secret, chatGptSession?.accessToken.orEmpty())
        status = Diagnostics.redact(summary, secrets).take(300)
        diagnostic = Diagnostics.report(phase, providerId, model, detail, secrets)
    }

    private fun failure(summary: String, phase: String, error: Throwable,
                        secret: String = "", includeMessage: Boolean = true) {
        failure(summary, phase, Diagnostics.exception(error, includeMessage), secret)
    }
    var connected by mutableStateOf(false)
        private set
    var starting by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    private var bridge: AgentTransport? = null
    val remoteAgent: Boolean get() = providerId == "antigravity-acp"
    private fun readyStatus() = if (remoteAgent) "Antigravity ACP · remoto" else when (autonomy) {
        "read_only" -> "KITT local · somente leitura"
        "autonomous" -> "KITT local · permissão total"
        else -> "KITT local · supervisionado"
    }
    private var reader: Job? = null
    private var session: String? = null
    private var cwd = ""
    private var promptId = 10
    private var activePromptId: Int? = null
    private var graphRequestId: Int? = null
    private var catalogRequest = false
    var catalogResult by mutableStateOf<JSONObject?>(null)
        private set
    var graphBusy by mutableStateOf(false)
        private set
    var graphResult by mutableStateOf<JSONObject?>(null)
        private set
    var graphError by mutableStateOf("")
        private set
    private val toolRows = mutableMapOf<String, Pair<Long, String>>()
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
        usage = ProjectUsage.load(prefs, activeProject.id)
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

    private fun activateProject(project: Project) {
        persistChanges()
        activeProject = project
        treeDirty = false
        usage = ProjectUsage.load(prefs, project.id)
        treeFolders = emptyMap()
        fileChanges = loadFileChanges(project.id)
        approvedChanges.clear()
        approvedDiffs.clear()
        recentDiffs = emptyMap()
        pluginInventory = emptyList()
        browseError = ""
        projects = projectStore.list()
        clearMessages()
        preview = null
        exportBytes = null
        slashOptions = emptyList()
        imports = emptyList()
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { workspaceFiles.list() } }
                .onSuccess { imports = it }
        }
    }

    fun chooseProject(project: Project) {
        if (!canChangeProject) return
        try {
            projectStore.select(project)
            activateProject(project)
            projectStatus = "Projeto selecionado."
        } catch (e: Exception) { failure("Falha ao selecionar projeto.", "Projetos", e) }
    }

    fun createProject(name: String) {
        if (!canChangeProject) return
        importing = true
        viewModelScope.launch {
            try {
                activateProject(withContext(Dispatchers.IO) { projectStore.create(name) })
                projectStatus = "Pasta privada criada."
            } catch (e: Exception) { failure("Falha ao criar projeto.", "Projetos", e) }
            finally { importing = false }
        }
    }

    fun openProjectFolder(uri: Uri?) {
        if (uri == null || !canChangeProject) return
        importing = true
        projectStatus = "Importando pasta selecionada..."
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { projectStore.importTree(uri) }
                activateProject(result.project)
                projectStatus = "Cópia local: ${result.files} arquivos importados, ${result.skipped} ignorados."
            } catch (e: Exception) {
                projectStatus = "Pasta não importada."
                failure("Falha ao abrir pasta.", "Projetos", e)
            } finally { importing = false }
        }
    }

    fun refreshProject() {
        if (!canChangeProject || activeProject.tree == null) return
        val selected = activeProject
        importing = true
        projectStatus = "Atualizando cópia local..."
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { projectStore.refresh(selected) }
                treeFolders = emptyMap()
                recentDiffs = emptyMap()
                preview = null
                projectStatus = "${result.updated} atualizados · ${result.unchanged} iguais · ${result.localChanges} alterações locais preservadas · ${result.conflicts} conflitos preservados · ${result.externalMissing} ausentes na origem (sem exclusão) · ${result.skipped} ignorados."
                imports = withContext(Dispatchers.IO) { workspaceFiles.list() }
            } catch (e: Exception) {
                failure("Falha ao atualizar pasta; alterações já realizadas foram preservadas.", "Sincronização SAF", e)
            } finally { importing = false }
        }
    }

    fun publishPreview(replaceExisting: Boolean = false) {
        val shown = preview ?: return
        if (activeProject.tree == null || !previewIsWorkspace || !canChangeProject || busy) return
        val project = activeProject
        importing = true
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { projectStore.publishNew(project, shown.first, shown.second.toByteArray(Charsets.UTF_8), replaceExisting) }
                add("status", "Arquivo publicado e verificado na pasta selecionada: " + shown.first)
            } catch (e: Exception) {
                failure("Não foi possível publicar na pasta original.", "Publicação SAF", e)
            } finally { importing = false }
        }
    }

    fun prepareBackupExport(path: String, launch: (String) -> Unit) {
        if (!previewIsWorkspace || preview?.first != path || !canChangeProject) return
        val project = activeProject
        importing = true
        viewModelScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { projectStore.readBackup(project, path) }
                if (project == activeProject && preview?.first == path) {
                    exportBytes = bytes
                    launch(path.substringAfterLast('/') + ".backup")
                }
            } catch (e: Exception) {
                failure("Backup indisponível para este arquivo.", "Backup SAF", e)
            } finally { importing = false }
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
                .onSuccess { previewIsWorkspace = false; preview = name to it }
                .onFailure { importStatus = "Não foi possível visualizar a cópia." }
        }
    }

    fun closePreview() { preview = null; previewIsWorkspace = false }

    fun browseWorkspace(path: String = "") {
        if (importing || browseBusy || remoteAgent || starting) return
        browseBusy = true
        browseError = ""
        val selected = activeProject
        val files = workspaceFiles
        viewModelScope.launch {
            try {
                val entries = withContext(Dispatchers.IO) { files.browse(path) }
                if (selected == activeProject) {
                    treeFolders = if (path.isEmpty()) mapOf("" to entries)
                        else if (treeFolders.size < 64 || path in treeFolders) treeFolders + (path to entries)
                        else { browseError = "Limite de pastas abertas. Atualize a árvore."; treeFolders }
                }
            } catch (e: Exception) {
                browseError = "Não foi possível abrir a pasta."
            } finally { browseBusy = false }
        }
    }

    fun refreshWorkspaceTree(expanded: List<String> = emptyList()) {
        if (importing || browseBusy || remoteAgent || starting) return
        browseBusy = true
        browseError = ""
        val selected = activeProject
        val files = workspaceFiles
        treeDirty = false
        viewModelScope.launch {
            try {
                val folders = withContext(Dispatchers.IO) {
                    buildMap<String, List<WorkspaceEntry>> {
                        put("", files.browse(""))
                        for (path in expanded.distinct().take(63)) {
                            runCatching { files.browse(path) }.getOrNull()?.let { put(path, it) }
                        }
                    }
                }
                if (selected == activeProject) treeFolders = folders
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { browseError = "Não foi possível atualizar a árvore." }
            finally { browseBusy = false }
        }
    }

    fun previewWorkspace(path: String) {
        if (importing || browseBusy || remoteAgent || starting) return
        val selected = activeProject
        val files = workspaceFiles
        viewModelScope.launch {
            try {
                val content = withContext(Dispatchers.IO) { files.readWorkspaceFile(path).toString(Charsets.UTF_8) }
                if (selected == activeProject) { previewIsWorkspace = true; preview = path to content }
            } catch (e: Exception) {
                failure("Arquivo não disponível para visualização de texto.", "Workspace", e)
            }
        }
    }

    fun prepareExport(path: String): Boolean {
        // Export the exact preview shown to the user, not a later version.
        val shown = preview ?: return false
        if (shown.first != path || !previewIsWorkspace) return false
        exportBytes = shown.second.toByteArray(Charsets.UTF_8)
        return true
    }

    fun finishExport(uri: Uri?) {
        val bytes = exportBytes
        exportBytes = null
        if (uri == null || bytes == null || uri.scheme != "content") return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val resolver = getApplication<Application>().contentResolver
                    resolver.openOutputStream(uri, "wt")?.use { it.write(bytes) }
                        ?: error("Destino indisponível.")
                }
                add("status", "Cópia do arquivo salva no destino escolhido.")
            } catch (e: Exception) {
                failure("Falha ao salvar cópia.", "Exportar arquivo", e)
            }
        }
    }

    private suspend fun permissionReply(id: Any, allow: Boolean) {
        emit(JSONObject().put("jsonrpc", "2.0").put("id", id)
            .put("result", JSONObject().put("outcome", JSONObject()
                .put("outcome", "selected").put("optionId", if (allow) "allow-once" else "reject-once"))))
    }

    fun decideFileApproval(allow: Boolean) {
        val pending = pendingFileApproval ?: return
        if (allow && !pending.comparisonReady) return
        pendingFileApproval = null
        val permitted = allow && autonomy == "supervised"
        if (permitted) {
            approvedChanges[pending.path] = pending.change
            pending.diff?.let { approvedDiffs[pending.path] = it }
        }
        viewModelScope.launch {
            try {
                permissionReply(pending.id, permitted)
                add("status", if (permitted) "Escrita autorizada: " + pending.path
                    else "Escrita recusada: " + pending.path)
            } catch (e: Exception) {
                approvedChanges.remove(pending.path)
                approvedDiffs.remove(pending.path)
                failure("Falha ao responder à aprovação.", "Aprovação ACP", e)
            }
        }
    }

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

    fun signInChatGpt(openBrowser: (String) -> Unit) {
        if (signingIn || starting || connected || discovering || providerId != "chatgpt-account") return
        signingIn = true
        clearDiagnostic()
        discoveredModels = emptyList()
        modelNames = emptyMap()
        loginCancelled = false
        accountReady = false
        chatGptSession = null
        status = "Preparando login oficial..."
        val host = prefs.getString("chatgptHost", null) ?: ("urn:uuid:" + java.util.UUID.randomUUID()).also {
            prefs.edit().putString("chatgptHost", it).apply()
        }
        val clientId = prefs.getString("chatgptClientId", null)
            ?: prefs.getString("chatgptPendingClientId", "").orEmpty()
        val subject = prefs.getString("chatgptSubject", null)
        viewModelScope.launch {
            try {
                ChatGptLoginService.start(getApplication<Application>())
                val attempt = withContext(Dispatchers.IO) {
                    python().getModule("mobile_chatgpt").callAttr("begin", host, clientId)
                }
                loginAttempt = attempt
                if (loginCancelled) attempt.callAttr("cancel")
                else {
                    val url = withContext(Dispatchers.IO) { attempt.callAttr("authorization_url").toString() }
                    try {
                        openBrowser(url)
                        status = "Autorize no navegador e retorne ao KITT em até 10 minutos."
                    } catch (_: Exception) {
                        attempt.callAttr("cancel")
                        throw LoginFailure("CALLBACK_BROWSER_UNAVAILABLE")
                    }
                }
                val callback = withContext(Dispatchers.IO) { JSONObject(attempt.callAttr("finish").toString()) }
                if (loginCancelled) { status = "Login cancelado."; return@launch }
                if (callback.has("error")) {
                    val code = callback.optString("error")
                    val summary = if (code == "CALLBACK_TIMEOUT") "O navegador não retornou ao KITT em 10 minutos. Inicie um novo login." else "Login ChatGPT: $code"
                    failure(summary, "OAuth callback", code)
                    return@launch
                }
                // Keep the issued registration if code exchange fails. It is not an authenticated account.
                prefs.edit().putString("chatgptPendingClientId", callback.getString("client_id")).apply()
                status = "Autorização recebida. Trocando código..."
                val result = withContext(Dispatchers.IO) { ChatGptHttp.exchange(callback) }
                if (loginCancelled) { status = "Login cancelado."; return@launch }
                status = "Verificando assinatura e permissões..."
                val verified = withContext(Dispatchers.Default) { ChatGptIdentity.verify(result, subject) }
                if (loginCancelled) { status = "Login cancelado."; return@launch }
                chatGptSession = verified
                accountReady = true
                if (clientId != verified.clientId) {
                    val editor = prefs.edit()
                    prefs.all.keys.filter { it == "session" || it.startsWith("session.") }.forEach { editor.remove(it) }
                    editor.apply()
                }
                prefs.edit().putString("chatgptClientId", verified.clientId)
                    .putString("chatgptSubject", verified.subject).remove("chatgptPendingClientId").apply()
                status = "Conta autorizada. Consultando modelos..."
            } catch (e: kotlinx.coroutines.CancellationException) {
                loginAttempt?.callAttr("cancel")
                throw e
            } catch (e: LoginFailure) {
                failure("Login ChatGPT: " + e.code, "OAuth HTTPS", e)
            } catch (e: IllegalArgumentException) {
                val allowed = setOf("INVALID_ID_TOKEN", "INVALID_SIGNING_HEADER", "INVALID_SIGNATURE",
                    "INVALID_ISSUER", "INVALID_AUDIENCE", "INVALID_TOKEN_TIME", "INVALID_SUBJECT",
                    "INVALID_NONCE", "ACCOUNT_MISMATCH", "PLAN_PERMISSION_MISSING", "INVALID_ACCESS_TOKEN")
                val code = e.message?.takeIf { it in allowed } ?: "IDENTITY_INVALID"
                val summary = if (code == "PLAN_PERMISSION_MISSING")
                    "Conta identificada, mas uso do plano não autorizado (PLAN_PERMISSION_MISSING)."
                else "Login ChatGPT: " + code
                failure(summary, "Validação OAuth", "$code\n" + Diagnostics.exception(e, false))
            } catch (e: Exception) {
                failure("Login ChatGPT: IDENTITY_OR_PROTOCOL_ERROR", "Validação OAuth", e, includeMessage = false)
            } finally {
                loginAttempt?.callAttr("cancel")
                loginAttempt = null
                ChatGptLoginService.stop(getApplication<Application>())
                signingIn = false
            }
            if (accountReady) discoverModels()
        }
    }

    fun cancelLogin() {
        loginCancelled = true
        loginAttempt?.callAttr("cancel")
    }

    fun forgetChatGptAccount() {
        if (signingIn || connected || starting || discovering) return
        chatGptSession = null
        accountReady = false
        discoveredModels = emptyList()
        model = ""
        val editor = prefs.edit().remove("chatgptClientId").remove("chatgptSubject").remove("chatgptPendingClientId")
        prefs.all.keys.filter { it == "session" || it.startsWith("session.") }.forEach { editor.remove(it) }
        editor.apply()
        status = "Conta removida do aplicativo."
    }

    private fun credential(): String? {
        if (providerId != "chatgpt-account") return key
        val active = chatGptSession
        if (active != null && active.valid()) return active.accessToken
        accountReady = false
        chatGptSession = null
        status = "Entre com a conta ChatGPT para continuar."
        return null
    }

    fun chooseProvider(id: String) {
        if (starting || connected || discovering || signingIn) return
        val selected = providers.firstOrNull { it.id == id } ?: return
        if (id == providerId) return
        providerId = id
        endpoint = selected.endpoint
        model = ""
        key = ""
        discoveredModels = emptyList()
        modelNames = emptyMap()
        clearDiagnostic()
        status = "Provedor selecionado"
    }

    fun changeEndpoint(value: String) {
        endpoint = value
        discoveredModels = emptyList()
        modelNames = emptyMap()
        model = ""
        // A credential entered for an earlier origin must not follow a URL edit.
        key = ""
    }

    fun discoverModels() {
        val selected = provider ?: return
        if (starting || connected || discovering || signingIn) return
        if (endpoint.isBlank()) { status = "Informe o endpoint."; return }
        if (!hasCredential) { status = "Autentique-se ou informe a chave do provedor."; return }
        val target = endpoint.trim()
        val secret = credential() ?: return
        discovering = true
        clearDiagnostic()
        discoveredModels = emptyList()
        modelNames = emptyMap()
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    if (selected.id == "chatgpt-account") ChatGptHttp.models(secret)
                    else JSONObject(python().getModule("mobile_providers").callAttr(
                        "discover", selected.id, target, secret
                    ).toString())
                }
                val models = result.getJSONArray("models")
                modelNames = (0 until models.length()).associate { i ->
                    val item = models.getJSONObject(i)
                    item.getString("id") to item.optString("name", item.getString("id"))
                }
                discoveredModels = (0 until models.length()).map { models.getJSONObject(it).getString("id") }
                    .distinct()
                if (model !in discoveredModels) model = discoveredModels.firstOrNull().orEmpty()
                status = if (discoveredModels.isNotEmpty()) "${discoveredModels.size} modelos encontrados"
                    else when (result.getString("status")) {
                        "AUTH_INVALID", "AUTH_REQUIRED" -> "Credencial recusada pelo provedor (401/403)."
                        "RATE_LIMITED" -> "Limite de requisições atingido (429)."
                        "TIMEOUT" -> "Tempo limite ao conectar ao provedor."
                        "UNREACHABLE" -> "Endpoint inacessível. Verifique a rede, HTTPS e servidor."
                        else -> "Descoberta: " + result.getString("status")
                    }
                if (discoveredModels.isEmpty()) failure(status, "Catálogo de modelos", result.optString("status"), secret)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: LoginFailure) {
                failure("Conta autorizada; catálogo: " + e.code, "Catálogo de modelos", e, secret)
            } catch (e: Exception) {
                failure("Falha ao consultar os modelos (MODELS_PROTOCOL).", "Catálogo de modelos", e, secret, false)
            } finally {
                discovering = false
            }
        }
    }

    fun connect() {
        val selected = provider ?: return
        if (starting || bridge != null || importing || discovering || signingIn || browseBusy) return
        if (!hasCredential) { status = "Autentique-se ou informe a chave do provedor."; return }
        if (!remoteAgent && model.isBlank()) { status = "Busque os modelos ou informe um ID válido."; return }
        if (remoteAgent && key.length < 32) { status = "Informe o token de pareamento do host (32+ caracteres)."; return }
        if (selected.id == "chatgpt-account" && model !in discoveredModels) {
            status = "Consulte os modelos autorizados da conta antes de conectar."; return
        }
        val uri = runCatching { java.net.URI(endpoint.trim()) }.getOrNull()
        if (uri?.scheme != "https" || uri.host.isNullOrBlank() ||
            uri.userInfo != null || uri.query != null || uri.fragment != null) {
            status = "Informe um endpoint HTTPS válido."
            return
        }
        val selectedEndpoint = endpoint.trim().trimEnd('/')
        val selectedModel = if (remoteAgent) "" else model.trim()
        val selectedAutonomy = autonomy
        val pluginJson = JSONArray(selectedPlugins.toList().sorted()).toString()
        val secret = credential() ?: return
        clearDiagnostic()
        activeSecret = secret
        starting = true
        clearMessages()
        status = if (remoteAgent) "Conectando ao Antigravity..." else "Inicializando KITT..."
        reader = viewModelScope.launch {
            try {
                // Publish the handle before cancellation can discard the result of startup.
                val active = withContext(kotlinx.coroutines.NonCancellable) {
                    val created = withContext(Dispatchers.IO) {
                        val app = getApplication<Application>()
                        if (selected.id == "antigravity-acp") RemoteAcpTransport(selectedEndpoint, secret)
                        else PythonTransport(python().getModule("mobile_bridge").callAttr(
                            "connect", projectStore.root(activeProject).absolutePath,
                            selected.id, selectedEndpoint, selectedModel, secret, selectedAutonomy, pluginJson
                        ))
                    }
                    bridge = created
                    created
                }
                // Never replay conversation history to a different provider or origin.
                if (prefs.getString("provider." + activeProject.id, "") != selected.id ||
                    prefs.getString("endpoint." + activeProject.id, "") != selectedEndpoint) {
                    prefs.edit().remove(sessionPrefKey).apply()
                }
                prefs.edit().putString("provider", selected.id).putString("endpoint", selectedEndpoint)
                    .putString("provider." + activeProject.id, selected.id)
                    .putString("endpoint." + activeProject.id, selectedEndpoint)
                    .putString("model", selectedModel).apply()
                while (isActive) {
                    val (batch, alive) = withContext(Dispatchers.IO) {
                        val frames = active.pollBatch().map { JSONObject(it) }
                        frames to active.alive()
                    }
                    try { handleBatch(batch) } finally { persistChanges() }
                    if (!alive && batch.isEmpty()) break
                }
                if (!status.startsWith("Erro") && (connected || (starting && status in setOf("Inicializando KITT...", "Conectando ao Antigravity...")))) status = "Runtime encerrado."
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                failure("Falha do runtime: " + e.javaClass.simpleName, "Inicialização do transporte", e, secret)
            } finally {
                val active = bridge
                if (active != null) {
                    withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                        runCatching { active.stop() }
                        while (active.alive()) delay(100)
                    }
                }
                pendingFileApproval = null
                approvedChanges.clear()
                approvedDiffs.clear()
                pluginInventory = emptyList()
                toolRows.clear()
                slashOptions = emptyList()
                bridge = null
                activeSecret = ""
                session = null
                connected = false
                busy = false
                starting = false
                activePromptId = null
                graphRequestId = null
                graphBusy = false
                clearGraph()
                catalogResult = null
                catalogRequest = false
                if (status == "Encerrando...") status = "Desconectado"
            }
        }
    }

    private suspend fun emit(frame: JSONObject) {
        val active = bridge ?: error("Runtime desconectado")
        withContext(Dispatchers.IO) { active.send(frame.toString()) }
    }

    private suspend fun request(id: Int?, method: String, params: JSONObject) {
        val frame = JSONObject().put("jsonrpc", "2.0").put("method", method).put("params", params)
        if (id != null) frame.put("id", id)
        emit(frame)
    }

    private fun clearMessages() {
        chatRows.clear()
        toolRows.clear()
        omittedMessages = 0
    }

    private fun appendMessage(role: String, text: String): Long {
        val id = ++messageId
        chatRows.add(ChatMessage(role, text, id))
        // The runtime owns durable history. Bound only the visible transcript.
        if (chatRows.size > 192) {
            val remove = chatRows.size - 160
            val oldest = chatRows[remove - 1].id
            chatRows.subList(0, remove).clear()
            omittedMessages += remove
            toolRows.entries.removeAll { it.value.first <= oldest }
        }
        return id
    }

    private fun add(role: String, text: String) {
        if (text.isEmpty()) return
        // Keep Compose text layout bounded, including long model outputs.
        var offset = 0
        while (offset < text.length) {
            val last = chatRows.lastOrNull()
            val merge = last != null && last.role == role && role != "status" && last.text.length < 32768
            val room = if (merge) 32768 - last!!.text.length else 32768
            var end = minOf(text.length, offset + room)
            if (end < text.length && Character.isHighSurrogate(text[end - 1]) && Character.isLowSurrogate(text[end])) end--
            if (end == offset) {
                // Start a new row rather than split a surrogate pair.
                appendMessage(role, text.substring(offset, offset + 2))
                offset += 2
                continue
            }
            val part = text.substring(offset, end)
            if (merge) chatRows[chatRows.lastIndex] = last!!.copy(text = last.text + part)
            else appendMessage(role, part)
            offset = end
        }
    }

    private suspend fun handleBatch(frames: List<JSONObject>) {
        // Coalesce adjacent token chunks but never reorder a tool/approval/terminal event.
        var role: String? = null
        val text = StringBuilder()
        fun flush() {
            role?.let { add(it, text.toString()) }
            role = null
            text.setLength(0)
        }
        for (frame in frames) {
            val update = if (frame.optString("method") == "session/update")
                frame.optJSONObject("params")?.optJSONObject("update") else null
            val chunkRole = when (update?.optString("sessionUpdate")) {
                "agent_message_chunk" -> if (remoteAgent) "Antigravity" else "KITT"
                "user_message_chunk" -> if (loading) "Você" else null
                else -> null
            }
            if (chunkRole != null) {
                if (role != chunkRole || text.length >= 32768) flush()
                role = chunkRole
                text.append(update?.optJSONObject("content")?.optString("text").orEmpty())
            } else {
                flush()
                handle(frame)
            }
        }
        flush()
    }

    private fun showTool(update: JSONObject, completed: Boolean) {
        val id = update.optString("toolCallId")
        val state = update.optString("status")
        val previous = toolRows[id]
        val title = previous?.second ?: update.optString("title", "Operação")
        val name = when (title) {
            "repo.list" -> "Listar arquivos"
            "repo.read" -> "Ler arquivo"
            "repo.write_file", "write_file" -> "Gravar arquivo"
            else -> title
        }
        val label = when (state) {
            "completed" -> "✓ $name · concluído"
            "failed" -> "$name · falhou"
            "cancelled" -> "$name · cancelado"
            else -> "$name · em execução"
        }
        val index = previous?.first?.let { rowId -> chatRows.indexOfLast { it.id == rowId } } ?: -1
        if (completed && previous == null) return
        if (index >= 0) {
            chatRows[index] = chatRows[index].copy(text = label)
        } else {
            toolRows[id] = appendMessage("status", label) to title
        }
        if (completed) toolRows.remove(id)
    }

    fun clearGraph() {
        graphResult = null
        graphError = ""
    }

    fun clearCatalog() { catalogResult = null; graphError = "" }

    fun queryCatalog(query: String = "", prefix: String = "kitt://", paths: List<String> = emptyList(), offset: Int = 0) {
        val sid = session ?: return
        if (!connected || remoteAgent || busy || graphBusy || importing) return
        graphBusy = true
        catalogRequest = true
        graphError = ""
        val id = ++promptId
        graphRequestId = id
        val args = JSONObject().put("action", if (paths.isNotEmpty()) "read" else if (query.isBlank()) "list" else "search")
            .put("prefix", prefix).put("query", query.take(256)).put("offset", offset).put("limit", 20)
        if (paths.isNotEmpty()) args.put("paths", JSONArray(paths))
        viewModelScope.launch {
            try {
                request(id, "kitt/vfs", JSONObject().put("sessionId", sid).put("query", args))
            } catch (e: Exception) {
                graphRequestId = null
                graphBusy = false
                catalogRequest = false
                graphError = "Falha ao consultar catálogo local."
                failure(graphError, "Catálogo", e)
            }
        }
    }

    fun queryGraph(action: String, query: String, target: String, hops: Int) {
        val sid = session ?: return
        if (!connected || remoteAgent || busy || graphBusy || importing) return
        graphBusy = true
        catalogRequest = false
        clearGraph()
        val id = ++promptId
        graphRequestId = id
        val args = JSONObject().put("action", action).put("hops", hops.coerceIn(1, 8)).put("limit", 20)
        if (action == "path") args.put("source", query.trim()).put("target", target.trim())
        else if (action in setOf("query", "neighbors", "affected", "symbol")) args.put("query", query.trim())
        viewModelScope.launch {
            try {
                request(id, "kitt/graph", JSONObject().put("sessionId", sid).put("query", args))
            } catch (e: Exception) {
                graphRequestId = null
                graphBusy = false
                graphError = "Falha ao consultar o grafo."
                failure(graphError, "Grafo local", e)
            }
        }
    }

    private suspend fun handle(frame: JSONObject) {
        val params = frame.optJSONObject("params") ?: JSONObject()
        when (frame.optString("method")) {
            "mobile/ready" -> {
                cwd = params.getString("cwd")
                val plugins = params.optJSONArray("plugins") ?: JSONArray()
                pluginInventory = (0 until minOf(plugins.length(), 100)).mapNotNull { i ->
                    val row = plugins.optJSONObject(i) ?: return@mapNotNull null
                    MobilePlugin(row.optString("name"), row.optString("description").take(240), row.optBoolean("active"))
                }
                val options = params.optJSONArray("slashOptions") ?: JSONArray()
                slashOptions = (0 until options.length()).mapNotNull { i ->
                    val entry = options.optJSONObject(i) ?: return@mapNotNull null
                    SlashOption(entry.optString("command"), entry.optString("description"), entry.optString("insertion"))
                }.filter { it.command.startsWith("/") && it.insertion.isNotBlank() }
                request(1, "initialize", JSONObject().put("protocolVersion", 1))
                return
            }
            "mobile/permission_denied" -> {
                add("status", "Permissão solicitada pelo agente remoto e recusada nesta versão.")
                return
            }
            "mobile/error" -> {
                val phase = params.optString("phase", "runtime")
                val message = params.optString("message")
                failure("Erro KITT ($phase): $message", phase, params.optString("details", message))
                return
            }
            "session/update" -> {
                val update = params.optJSONObject("update") ?: return
                when (update.optString("sessionUpdate")) {
                    "agent_message_chunk" -> add(if (remoteAgent) "Antigravity" else "KITT", update.optJSONObject("content")?.optString("text").orEmpty())
                    "user_message_chunk" -> if (loading) add("Você", update.optJSONObject("content")?.optString("text").orEmpty())
                    "tool_call" -> showTool(update, false)
                    "tool_call_update" -> {
                        val receipt = update.optJSONObject("rawOutput")?.optJSONObject("workspace_write")
                        showTool(update, true)
                        if (!remoteAgent && receipt?.optBoolean("verified") == true) {
                            val path = receipt.optString("path")
                            val bytes = receipt.optLong("bytes", -1L)
                            if (path.isNotBlank() && bytes in 0L..WorkspaceFiles.MAX_BYTES.toLong()) {
                                if (WorkspaceFiles.validWorkspacePath(path)) recordVerifiedChange(path, receipt.optString("change"))
                                add("status", "Arquivo gravado e verificado: $path ($bytes bytes)")
                            }
                        }
                    }
                }
                return
            }
            "session/request_permission" -> {
                val call = params.optJSONObject("toolCall")
                val raw = call?.optJSONObject("rawInput")
                val path = raw?.optString("path").orEmpty()
                val content = raw?.opt("content")
                val id = frame.opt("id")
                if (!remoteAgent && autonomy == "supervised" && id is String && id.startsWith("kitt_permission_") &&
                    params.optString("sessionId") == session && busy && pendingFileApproval == null &&
                    call?.optString("title") == "write_file" && call.optString("kind") == "edit" &&
                    WorkspaceFiles.validWorkspacePath(path) && content is String &&
                    content.toByteArray(Charsets.UTF_8).size <= WorkspaceFiles.MAX_BYTES &&
                    '\u0000' !in content) {
                    val approval = FileApproval(id, path, content)
                    pendingFileApproval = approval
                    status = "Aguardando aprovação de escrita"
                    val files = workspaceFiles
                    viewModelScope.launch {
                        val comparison = withContext(Dispatchers.IO) {
                            runCatching {
                                val original = files.readExistingWorkspaceFile(path)?.toString(Charsets.UTF_8)
                                val diff = LineDiff.compare(original.orEmpty(), content)
                                val change = if (original == null) "A" else if (original == content) "N" else "M"
                                diff to change
                            }
                        }
                        if (pendingFileApproval?.id == id) {
                            val observed = comparison.getOrNull()
                            pendingFileApproval = approval.copy(diff = observed?.first, change = observed?.second ?: "V", comparisonReady = true,
                                comparison = if (observed?.second == "A") "Novo arquivo na cópia local"
                                else if (observed != null) "Comparação com a cópia local observada"
                                else "Original indisponível; confira o conteúdo integral.")
                        }
                    }
                } else if (id != null && id != JSONObject.NULL) {
                    add("status", "Operação recusada pelo perfil de segurança.")
                    permissionReply(id, false)
                }
                return
            }
        }
        val id = frame.optInt("id", -1)
        val error = frame.optJSONObject("error")
        val result = frame.optJSONObject("result") ?: JSONObject()
        if (id == graphRequestId) {
            graphRequestId = null
            graphBusy = false
            if (error == null) {
                if (catalogRequest) catalogResult = result else graphResult = result
            } else graphError = Diagnostics.redact(error.optString("message"), listOf(activeSecret, key))
            catalogRequest = false
            return
        }
        if (id == 1 && error == null) {
            val saved = if (remoteAgent) null else prefs.getString(sessionPrefKey, null)
            loading = saved != null
            val body = JSONObject().put("cwd", cwd).put("mcpServers", JSONArray())
            if (saved != null) body.put("sessionId", saved)
            request(2, if (loading) "session/load" else "session/new", body)
        } else if (id == 2) {
            if (error != null && loading) {
                loading = false
                clearMessages()
                prefs.edit().remove(sessionPrefKey).apply()
                request(2, "session/new", JSONObject().put("cwd", cwd).put("mcpServers", JSONArray()))
                return
            }
            if (error != null) {
                failure("Erro KITT (sessão ACP): " + error.optInt("code"), "Sessão ACP",
                    "JSON-RPC ${error.optInt("code")}: ${error.optString("message")}")
                bridge?.stop()
                return
            }
            session = if (loading) prefs.getString(sessionPrefKey, null) else result.optString("sessionId")
            loading = false
            if (session.isNullOrBlank()) {
                failure("Sessão inválida.", "Sessão ACP", "O agente não retornou um identificador de sessão válido.")
                bridge?.stop()
                return
            }
            if (!remoteAgent) prefs.edit().putString(sessionPrefKey, session).apply()
            connected = true
            starting = false
            key = ""
            status = readyStatus()
        } else if (id == activePromptId) {
            pendingFileApproval = null
            approvedChanges.clear()
            approvedDiffs.clear()
            busy = false
            activePromptId = null
            if (!remoteAgent && error == null) result.optJSONObject("_meta")?.optJSONObject("kittUsage")?.let { observed ->
                usage = usage.record(prefs, activeProject.id, observed)
            }
            if (error != null) {
                failure("Erro na resposta do agente: " + error.optInt("code"), "Prompt ACP",
                    "JSON-RPC ${error.optInt("code")}: ${error.optString("message")}")
                add("status", status)
            }
            else {
                val reason = result.optString("stopReason")
                val detail = result.optJSONObject("_meta")?.optString("kittError").orEmpty()
                when {
                    detail.isNotBlank() -> failure("Operação interrompida", "Execução ACP", detail)
                    reason == "cancelled" -> status = "Operação cancelada"
                    reason == "refusal" -> status = "Operação não concluída"
                    reason == "end_turn" -> status = readyStatus()
                    else -> status = "Turno encerrado: $reason"
                }
            }
            toolRows.clear()
        } else if (error != null) {
            failure("Erro de protocolo ACP: " + error.optInt("code"), "Protocolo ACP",
                "JSON-RPC ${error.optInt("code")}: ${error.optString("message")}")
            bridge?.stop()
        }
    }

    fun send(text: String): Boolean {
        val id = session ?: return false
        if (!connected || busy || graphBusy || importing || browseBusy || text.isBlank() || text.toByteArray().size > 65536) return false
        busy = true
        toolRows.clear()
        clearDiagnostic()
        status = "Processando..."
        appendMessage("Você", text)
        val requestId = ++promptId
        activePromptId = requestId
        viewModelScope.launch {
            try {
                val params = JSONObject().put("sessionId", id)
                    .put("prompt", JSONArray().put(JSONObject().put("type", "text").put("text", text)))
                if (!remoteAgent) params.put("_meta", JSONObject().put("kittMode", if (autonomy == "read_only") "ask" else turnMode))
                request(requestId, "session/prompt", params)
            } catch (e: Exception) {
                activePromptId = null
                busy = false
                failure("Falha ao enviar.", "Envio ACP", e)
            }
        }
        return true
    }

    fun cancel() {
        if (pendingFileApproval != null) {
            decideFileApproval(false)
            return
        }
        val id = session ?: return
        viewModelScope.launch {
            runCatching { request(null, "session/cancel", JSONObject().put("sessionId", id)) }
                .onFailure { failure("Falha ao cancelar.", "Cancelamento ACP", it) }
        }
    }

    fun disconnect() {
        status = "Encerrando..."
        connected = false
        starting = true
        reader?.cancel()
    }

    fun newSession() {
        if (!connected || busy || graphBusy || remoteAgent) return
        viewModelScope.launch {
            loading = false
            connected = false
            starting = true
            clearMessages()
            prefs.edit().remove(sessionPrefKey).apply()
            request(2, "session/new", JSONObject().put("cwd", cwd).put("mcpServers", JSONArray()))
        }
    }
}
