package com.kitt.agent

import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.platform.LocalContext
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import android.content.ClipboardManager
import android.content.ClipData
import android.widget.Toast
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Background = Color(0xFF191D22)
private val Surface = Color(0xFF2A3037)
private val Foreground = Color(0xFFD7DCE2)
private val Muted = Color(0xFFA1AAB4)
private val Accent = Color(0xFFA7B1CC)

class MainActivity : ComponentActivity() {
    private val agent: AgentViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Accent, onPrimary = Background,
                background = Background, onBackground = Foreground,
                surface = Surface, onSurface = Foreground,
                onSurfaceVariant = Muted, outline = Color(0xFF414952)
            ), shapes = Shapes(
                extraSmall = RoundedCornerShape(6.dp),
                small = RoundedCornerShape(8.dp),
                medium = RoundedCornerShape(12.dp),
                large = RoundedCornerShape(14.dp),
                extraLarge = RoundedCornerShape(18.dp)
            ), typography = Typography(
                bodyLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
                bodyMedium = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
                bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
                labelLarge = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium)
            )) {
                AgentScreen(agent)
            }
        }
    }
}

@Composable
private fun AgentScreen(agent: AgentViewModel) {
    val context = LocalContext.current
    var input by rememberSaveable(agent.activeProject.id) { mutableStateOf("") }
    val list = rememberLazyListState()
    val messages = agent.messages
    var showDiagnostic by remember { mutableStateOf(false) }
    var showModelPicker by remember { mutableStateOf(false) }
    var showProjects by remember { mutableStateOf(false) }
    var showGraph by remember { mutableStateOf(false) }
    var showCatalog by remember { mutableStateOf(false) }
    var showWorkspace by remember { mutableStateOf(false) }
    var showUsage by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    if (showSettings) AgentSettingsDialog(agent) { showSettings = false }
    if (showWorkspace && !agent.remoteAgent) WorkspaceBrowser(agent) { showWorkspace = false }
    if (showUsage) AlertDialog(onDismissRequest = { showUsage = false }, title = { Text("Consumo do projeto") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Requests: " + agent.usage.requests)
            Text("Tokens de entrada: " + agent.usage.input)
            Text("Tokens de saída: " + agent.usage.output)
            Text("Tools: " + agent.usage.tools + " · Turnos reportados: " + agent.usage.turns)
            Text("Contadores locais: uso informado pelo provedor quando disponível, estimado nos demais casos. Não representam faturamento.", color = Muted, fontSize = 11.sp)
        } }, confirmButton = { TextButton(onClick = { showUsage = false }) { Text("Fechar") } })
    if (showCatalog && agent.connected && !agent.remoteAgent) CapabilityCatalogDialog(agent, onSelect = { command -> input = command; showCatalog = false }) { showCatalog = false }
    if (showGraph && agent.connected && !agent.remoteAgent) KnowledgeGraphDialog(agent) { showGraph = false }
    var createProject by remember { mutableStateOf(false) }
    var projectName by remember { mutableStateOf("") }
    var publishConfirm by remember { mutableStateOf(false) }
    fun copyReport(report: String) {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText("KITT diagnóstico", report))
        Toast.makeText(context, "Diagnóstico copiado", Toast.LENGTH_SHORT).show()
    }
    if (showDiagnostic) agent.diagnostic?.let { report ->
        AlertDialog(onDismissRequest = { showDiagnostic = false }, title = { Text("Detalhes do erro") },
            text = { SelectionContainer {
                Text(report, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                    modifier = Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()))
            } }, confirmButton = { TextButton(onClick = { copyReport(report) }) { Text("Copiar tudo") } },
            dismissButton = { TextButton(onClick = { showDiagnostic = false }) { Text("Fechar") } })
    }
    if (showModelPicker) ModelPicker(agent.discoveredModels, agent.modelNames, agent.model,
        onSelect = { agent.model = it; showModelPicker = false }, onDismiss = { showModelPicker = false })
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { agent.openProjectFolder(it) }
    if (showProjects) AlertDialog(onDismissRequest = { showProjects = false },
        title = { Text("Projetos", fontSize = 17.sp) }, text = {
            Column {
                if (!agent.canChangeProject) Text("Desconecte o agente para trocar de projeto.", color = Muted, fontSize = 12.sp)
                LazyColumn(Modifier.heightIn(max = 260.dp)) {
                    items(agent.projects, key = { it.id }) { project ->
                        TextButton(onClick = { agent.chooseProject(project); showProjects = false },
                            enabled = agent.canChangeProject, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.weight(1f)) {
                                Text(project.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(if (project.tree == null) "Pasta privada" else "Pasta externa • cópia local", color = Muted, fontSize = 11.sp)
                            }
                            if (project.id == agent.activeProject.id) Text("✓")
                        }
                    }
                }
                HorizontalDivider()
                if (agent.activeProject.tree != null) TextButton(enabled = agent.canChangeProject, onClick = {
                    showProjects = false; agent.refreshProject()
                }) { Text("Atualizar cópia da pasta original") }
                TextButton(enabled = agent.canChangeProject, onClick = {
                    showProjects = false; folderPicker.launch(null)
                }) { Text("Abrir pasta do Android") }
                TextButton(enabled = agent.canChangeProject, onClick = {
                    showProjects = false; projectName = ""; createProject = true
                }) { Text("Novo projeto privado") }
            }
        }, confirmButton = { TextButton(onClick = { showProjects = false }) { Text("Fechar") } })
    if (createProject) AlertDialog(onDismissRequest = { createProject = false },
        title = { Text("Novo projeto", fontSize = 17.sp) },
        text = { OutlinedTextField(projectName, { projectName = it.take(80) },
            label = { Text("Nome") }, singleLine = true) },
        confirmButton = { TextButton(enabled = projectName.isNotBlank(), onClick = {
            agent.createProject(projectName); createProject = false
        }) { Text("Criar pasta") } },
        dismissButton = { TextButton(onClick = { createProject = false }) { Text("Cancelar") } })
    val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { agent.importFiles(it) }
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { agent.finishExport(it) }
    agent.pendingFileApproval?.let { approval ->
        AlertDialog(onDismissRequest = { agent.decideFileApproval(false) },
            title = { Text("Autorizar gravação?") },
            text = {
                Column {
                    Text(approval.path, fontWeight = FontWeight.Medium)
                    Text("O agente gravará exatamente este conteúdo no workspace privado. Um arquivo existente poderá ser substituído.", color = Muted, fontSize = 12.sp)
                    var showDiff by remember(approval.id) { mutableStateOf(true) }
                    Text(approval.comparison, color = Muted, fontSize = 11.sp)
                    if (approval.diff != null) Row {
                        TextButton(onClick = { showDiff = true }, enabled = !showDiff) { Text("Alterações") }
                        TextButton(onClick = { showDiff = false }, enabled = showDiff) { Text("Conteúdo integral") }
                    }
                    if (showDiff && approval.diff != null) DiffPreview(approval.diff)
                    else SelectionContainer {
                        Text(approval.content, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                            modifier = Modifier.heightIn(max = 350.dp).verticalScroll(rememberScrollState()))
                    }
                }
            },
            confirmButton = { TextButton(enabled = approval.comparisonReady, onClick = { agent.decideFileApproval(true) }) { Text("Autorizar uma vez") } },
            dismissButton = { TextButton(onClick = { agent.decideFileApproval(false) }) { Text("Recusar") } })
    }
    if (publishConfirm) AlertDialog(onDismissRequest = { publishConfirm = false },
        title = { Text("Publicar arquivo na pasta original?") },
        text = { Text("Criar um arquivo novo ou atualizar um existente somente se o original não mudou. A atualização guarda um backup recuperável, mas o Android não garante substituição atômica.") },
        confirmButton = { TextButton(onClick = { publishConfirm = false; agent.publishPreview(true) }) { Text("Publicar com backup") } },
        dismissButton = { TextButton(onClick = { publishConfirm = false }) { Text("Cancelar") } })
    agent.preview?.let { (name, contents) ->
        AlertDialog(onDismissRequest = agent::closePreview, title = { Text(name) },
            text = {
                FileContentPreview(name, contents, if (agent.previewIsWorkspace) agent.recentDiffs[name] else null)
            }, confirmButton = {
                if (agent.previewIsWorkspace) {
                    Column {
                        if (agent.activeProject.tree != null) {
                            TextButton(enabled = agent.canChangeProject && !agent.busy,
                                onClick = { publishConfirm = true }) { Text("Publicar") }
                            TextButton(enabled = agent.canChangeProject,
                                onClick = { agent.prepareBackupExport(name) { exportPicker.launch(it) } }) { Text("Exportar backup") }
                        }
                        TextButton(onClick = {
                            if (agent.prepareExport(name)) exportPicker.launch(name.substringAfterLast('/'))
                        }) { Text("Salvar cópia") }
                    }
                } else TextButton(onClick = { copyReport(contents) }) { Text("Copiar") }
            }, dismissButton = { TextButton(onClick = agent::closePreview) { Text("Fechar") } })
    }
    var followTail by remember { mutableStateOf(true) }
    val dragged by list.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragged) {
        if (dragged) followTail = false
        else if (!list.canScrollForward) followTail = true
    }
    LaunchedEffect(messages.lastOrNull()?.id, messages.lastOrNull()?.text?.length, followTail) {
        if (messages.isNotEmpty() && followTail && !dragged) {
            list.scrollToItem(messages.lastIndex + if (agent.omittedMessages > 0) 1 else 0)
            val layout = list.layoutInfo
            layout.visibleItemsInfo.lastOrNull()?.let { item ->
                list.scrollBy((item.offset + item.size - layout.viewportEndOffset).coerceAtLeast(0).toFloat())
            }
        }
    }
    Column(Modifier.fillMaxSize().background(Background).systemBarsPadding().imePadding().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("KITT", color = Foreground, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                SelectionContainer { Text(agent.status, color = Muted, fontSize = 12.sp) }
            }
            TextButton(onClick = { showSettings = true }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("⚙", fontSize = 19.sp) }
            if (agent.connected) {
                if (!agent.remoteAgent) TextButton(onClick = agent::newSession, enabled = !agent.busy && !agent.graphBusy) { Text("Novo") }
                TextButton(onClick = agent::disconnect) { Text("Sair") }
            } else if (agent.starting) TextButton(onClick = agent::disconnect) { Text("Cancelar") }
        }
        if (!agent.remoteAgent) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { showProjects = true }, enabled = !agent.starting,
                    modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                    Text("▸ " + agent.activeProject.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                TextButton(onClick = { showWorkspace = true },
                    enabled = !agent.starting && !agent.importing,
                    contentPadding = PaddingValues(horizontal = 8.dp)) { Text(if (agent.fileChanges.isEmpty()) "Arquivos" else "Arquivos (${agent.fileChanges.size})", fontSize = 12.sp) }
                TextButton(onClick = { showUsage = true }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text("Uso", fontSize = 12.sp)
                }
            }
            if (!agent.connected && agent.projectStatus.isNotBlank())
                Text(agent.projectStatus, color = Muted, fontSize = 11.sp)
        }
        agent.diagnostic?.let { report ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { showDiagnostic = true }) { Text("Detalhes do erro") }
                TextButton(onClick = { copyReport(report) }) { Text("Copiar erro") }
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 6.dp), color = Color(0xFF414952))
        if (!agent.connected && !agent.starting) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
            Text("Provedor de modelo ou agente", fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Text("Runtime local · APIs oficiais e gateways HTTPS", color = Muted, fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
            var providerMenu by remember { mutableStateOf(false) }
            Box(Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = { providerMenu = true },
                    enabled = agent.providers.isNotEmpty() && !agent.discovering && !agent.signingIn,
                    modifier = Modifier.fillMaxWidth()) {
                    Text(agent.provider?.name ?: "Carregando provedores...")
                }
                DropdownMenu(expanded = providerMenu, onDismissRequest = { providerMenu = false }) {
                    agent.providers.forEach { option ->
                        DropdownMenuItem(text = { Text(option.name) }, onClick = {
                            agent.chooseProvider(option.id)
                            providerMenu = false
                        })
                    }
                }
            }
            val gatewayHelp = when (agent.providerId) {
                "antigravity-acp" -> "Agente oficial em computador/servidor. Autentique agy no host, inicie a ponte ACP e informe a URL HTTPS e o token de pareamento. O modelo vem das configurações do agente."
                "chatgpt-account" -> "Entre no navegador com sua conta ChatGPT e autorize o uso do plano, quando elegível. Não precisa de API key nem gateway."
                "chatgpt-gateway", "kitt-reverse-proxy" ->
                    "Configure o KITT Reverse Proxy em outro dispositivo e autentique-se nele. Informe aqui o endpoint HTTPS e a chave do gateway, não a senha da conta."
                "antigravity-gateway", "codex-gateway" ->
                    "Requer um servidor externo com uma integração autorizada que exponha uma API OpenAI-compatible. O APK não inclui o harness nem o login da conta."
                "openai" -> "Use uma chave da plataforma OpenAI API. Uma assinatura ChatGPT não é uma chave API."
                else -> null
            }
            gatewayHelp?.let {
                Text(it, color = Muted, fontSize = 12.sp, modifier = Modifier.padding(vertical = 8.dp))
            }
            OutlinedTextField(agent.endpoint, agent::changeEndpoint, label = { Text("Endpoint HTTPS") },
                readOnly = agent.provider?.editable != true || agent.discovering,
                singleLine = true, modifier = Modifier.fillMaxWidth())
            if (agent.providerId == "chatgpt-account") {
                Button(onClick = {
                    agent.signInChatGpt { url ->
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    }
                }, enabled = !agent.signingIn && !agent.discovering,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    Text(if (agent.accountReady) "Reautorizar conta ChatGPT" else "Continue with ChatGPT")
                }
                if (agent.accountReady) Text("Conta ChatGPT autorizada", color = Accent, fontSize = 13.sp)
                if (agent.signingIn) TextButton(onClick = agent::cancelLogin) { Text("Cancelar login") }
                else TextButton(onClick = agent::forgetChatGptAccount, enabled = !agent.discovering) {
                    Text("Trocar conta")
                }
            } else {
                OutlinedTextField(agent.key, { agent.key = it }, label = {
                    Text(if (agent.remoteAgent) "Token de pareamento" else if (agent.provider?.requiresKey == true) "Chave API" else "Chave API (opcional)")
                }, enabled = !agent.discovering,
                    visualTransformation = PasswordVisualTransformation(), singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            }
            if (!agent.remoteAgent) {
            OutlinedButton(onClick = agent::discoverModels,
                enabled = !agent.discovering && agent.provider != null && agent.endpoint.isNotBlank() &&
                    agent.hasCredential && !agent.signingIn,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Text(if (agent.discovering) "Consultando..." else "Buscar modelos")
            }
            OutlinedButton(onClick = { showModelPicker = true },
                enabled = agent.discoveredModels.isNotEmpty() && !agent.discovering && !agent.signingIn,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Text(if (agent.model.isNotBlank()) agent.modelNames[agent.model] ?: agent.model
                    else "Selecionar modelo", modifier = Modifier.weight(1f))
                Text("▾")
            }
            if (agent.providerId != "chatgpt-account") {
                OutlinedTextField(agent.model, { agent.model = it.take(512) }, label = { Text("ID do modelo (opcional: digite sem buscar)") }, singleLine = true, enabled = !agent.discovering, modifier = Modifier.fillMaxWidth())
            } else if (agent.discoveredModels.isEmpty()) {
                Text("Busque os modelos autorizados da conta.", color = Muted, fontSize = 12.sp)
            }
            }
            Text("Credenciais de acesso ficam somente nesta sessão. O endpoint receberá os prompts do agente.",
                color = Muted, fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp))
            Button(agent::connect, enabled = agent.provider != null && (agent.remoteAgent || (agent.model.isNotBlank() && (agent.providerId != "chatgpt-account" || agent.model in agent.discoveredModels))) && !agent.importing &&
                !agent.discovering && !agent.signingIn && agent.hasCredential, modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(6.dp)) { Text(if (agent.remoteAgent) "Conectar agente Antigravity" else "Conectar") }
            Spacer(Modifier.height(6.dp))
            Text(if (agent.remoteAgent) "O agente opera no workspace do host; arquivos locais não são enviados." else when (agent.autonomy) {
                "read_only" -> "Workspace privado · somente leitura."
                "autonomous" -> "Workspace privado · gravações automáticas."
                else -> "Workspace privado · gravações supervisionadas."
            },
                color = Muted, fontSize = 12.sp)
            if (!agent.remoteAgent) {
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Color(0xFF414952))
            Text("Arquivos do workspace", fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Text("Importe cópias de código ou texto. O agente poderá incluir seu conteúdo no contexto enviado ao provedor configurado. Não selecione segredos.", color = Muted, fontSize = 12.sp)
            OutlinedButton(onClick = { documentPicker.launch(arrayOf("*/*")) },
                enabled = !agent.importing, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Text(if (agent.importing) "Importando..." else "Selecionar arquivos")
            }
            if (agent.importStatus.isNotEmpty()) Text(agent.importStatus, fontSize = 12.sp, color = Muted)
            agent.imports.forEach { file ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(file.name, color = Foreground, fontSize = 14.sp)
                        Text("${file.bytes} bytes · imports/", color = Muted, fontSize = 11.sp)
                    }
                    TextButton(onClick = { agent.previewFile(file.name) }, enabled = !agent.importing) { Text("Ver") }
                    TextButton(onClick = { agent.removeImport(file.name) }, enabled = !agent.importing) { Text("Remover cópia") }
                }
            }
            }
            }
        } else if (agent.starting) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list,
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (messages.isEmpty()) item {
                    Text("Como posso ajudar?", fontSize = 16.sp, color = Foreground)
                    Text("O agente está conectado. Envie uma tarefa.", color = Muted)
                }
                if (agent.omittedMessages > 0) item(key = "older") {
                    Text("Exibindo mensagens recentes · ${agent.omittedMessages} linhas anteriores fora da janela visual.", color = Muted, fontSize = 11.sp)
                }
                itemsIndexed(messages, key = { _, message -> message.id }) { index, message ->
                    if (message.role == "status") {
                        Text(message.text, color = Muted, fontSize = 12.sp, modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 3.dp))
                    } else Column(Modifier.fillMaxWidth().background(if (message.role == "Você") Surface else Background, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 5.dp)) {
                        Text(message.role, color = Accent, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(5.dp))
                        SelectionContainer {
                            if (message.role in setOf("KITT", "Antigravity") && message.text.length <= 65536 && (!agent.busy || index < messages.lastIndex))
                                MarkdownText(message.text)
                            else Text(message.text, color = Foreground, fontSize = 14.sp)
                        }
                    }
                }
            }
            if (!followTail) TextButton(onClick = { followTail = true }, modifier = Modifier.align(Alignment.End)) { Text("Ir para o final") }
            if (agent.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
            if (!agent.remoteAgent) {
                var modeMenu by remember { mutableStateOf(false) }
                val modeLabels = mapOf("auto" to "Agente", "code" to "Editar arquivos", "ask" to "Perguntar")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { showCatalog = true; agent.clearCatalog(); agent.queryCatalog() }, enabled = !agent.busy && !agent.graphBusy,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) { Text("Catálogo", fontSize = 12.sp) }
                    TextButton(onClick = { showGraph = true; agent.clearGraph() }, enabled = !agent.busy && !agent.graphBusy,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) { Text("Grafo", fontSize = 12.sp) }
                    Box {
                    TextButton(onClick = { modeMenu = true }, enabled = !agent.busy,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
                        Text((modeLabels[agent.turnMode] ?: "Agente") + " ▾", fontSize = 12.sp)
                    }
                    DropdownMenu(expanded = modeMenu, onDismissRequest = { modeMenu = false }) {
                        modeLabels.forEach { (mode, label) ->
                            DropdownMenuItem(text = { Text(label, fontSize = 13.sp) },
                                onClick = { agent.selectTurnMode(mode); modeMenu = false })
                        }
                    }
                }
            }
            }
            val slashQuery = input.takeIf { !agent.remoteAgent && it.startsWith("/") && !it.contains(' ') && !it.contains('\n') }
            val inputFits = remember(input) { input.length <= 65536 && input.toByteArray().size <= 65536 }
            val matches = remember(slashQuery, agent.slashOptions) {
                if (slashQuery != null) agent.slashOptions.filter {
                    it.command.contains(slashQuery.drop(1), ignoreCase = true) ||
                        it.description.contains(slashQuery.drop(1), ignoreCase = true)
                } else emptyList()
            }
            if (slashQuery != null && !agent.remoteAgent && !agent.busy) {
                Surface(shape = RoundedCornerShape(12.dp), color = Surface, modifier = Modifier.fillMaxWidth()) {
                    LazyColumn(Modifier.heightIn(max = 180.dp).padding(4.dp)) {
                        if (matches.isEmpty()) item { Text("Nenhum comando disponível.", color = Muted, modifier = Modifier.padding(8.dp)) }
                        items(matches, key = { it.command }) { option ->
                            TextButton(onClick = {
                                if (option.command == "/catalog" || option.command == "/tool:vfs.catalog") { input = ""; agent.clearCatalog(); showCatalog = true; agent.queryCatalog() }
                                else if (option.command == "/graph") { input = ""; agent.clearGraph(); showGraph = true }
                                else input = option.insertion
                            }, modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                                Column(Modifier.weight(1f)) {
                                    Text(option.command, fontSize = 13.sp)
                                    Text(option.description, color = Muted, fontSize = 11.sp, maxLines = 2)
                                }
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!agent.remoteAgent) TextButton(onClick = { input = "/" }, enabled = !agent.busy,
                    contentPadding = PaddingValues(horizontal = 6.dp), modifier = Modifier.width(40.dp)) { Text("/") }
                OutlinedTextField(input, { input = it.take(65536) }, modifier = Modifier.weight(1f),
                    placeholder = { Text(when (agent.turnMode) {
                        "code" -> "O que deseja criar ou editar?"
                        "ask" -> "Faça uma pergunta"
                        else -> "Mensagem ou /"
                    }) }, maxLines = 4, isError = !inputFits, shape = RoundedCornerShape(8.dp))
                Spacer(Modifier.width(8.dp))
                if (agent.busy) OutlinedButton(agent::cancel) { Text("Parar") }
                else Button(onClick = { if (agent.send(input)) { input = ""; followTail = true } },
                    enabled = input.isNotBlank() && slashQuery == null && !agent.importing && !agent.graphBusy && !agent.browseBusy && inputFits,
                    shape = RoundedCornerShape(8.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) { Text("Enviar") }
            }
        }
    }
}

@Composable
private fun ModelPicker(models: List<String>, names: Map<String, String>, selected: String,
                        onSelect: (String) -> Unit, onDismiss: () -> Unit) {
    var search by remember { mutableStateOf("") }
    val filtered = remember(models, names, search) {
        val query = search.trim()
        models.filter { id -> id.contains(query, ignoreCase = true) ||
            (names[id] ?: id).contains(query, ignoreCase = true) }
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Selecionar modelo") },
        text = {
            Column {
                OutlinedTextField(search, { search = it }, singleLine = true,
                    label = { Text("Pesquisar nome ou ID") }, modifier = Modifier.fillMaxWidth())
                Text("${filtered.size} de ${models.size} modelos", color = Muted,
                    fontSize = 12.sp, modifier = Modifier.padding(vertical = 8.dp))
                LazyColumn(Modifier.heightIn(max = 320.dp).fillMaxWidth()) {
                    if (filtered.isEmpty()) item { Text("Nenhum modelo encontrado.") }
                    items(filtered, key = { it }) { id ->
                        TextButton(onClick = { onSelect(id) }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.weight(1f)) {
                                Text(names[id] ?: id)
                                if (names[id] != null && names[id] != id)
                                    Text(id, color = Muted, fontSize = 11.sp)
                            }
                            if (id == selected) Text("✓")
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = onDismiss) { Text("Fechar") } })
}


@Composable
private fun KnowledgeGraphDialog(agent: AgentViewModel, onDismiss: () -> Unit) {
    val actions = linkedMapOf(
        "stats" to "Visão geral", "query" to "Buscar", "neighbors" to "Vizinhos",
        "affected" to "Impacto", "path" to "Caminho", "hubs" to "Centrais", "communities" to "Grupos", "symbol" to "Símbolo exato"
    )
    var action by remember { mutableStateOf("stats") }
    var query by remember { mutableStateOf("") }
    var target by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var hops by remember { mutableStateOf(2) }
    val needsQuery = action in setOf("query", "neighbors", "affected", "path", "symbol")
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Grafo do projeto") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Consulta local · sem chamadas à LLM", color = Muted, fontSize = 12.sp)
                Box {
                    OutlinedButton(onClick = { menu = true }, enabled = !agent.graphBusy) {
                        Text(actions[action] ?: action)
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        actions.forEach { (key, label) ->
                            DropdownMenuItem(text = { Text(label) }, onClick = {
                                action = key; menu = false; agent.clearGraph()
                            })
                        }
                    }
                }
                if (needsQuery) OutlinedTextField(query, { query = it.take(512) },
                    label = { Text(if (action == "path") "Origem" else "Arquivo ou símbolo") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                if (action == "path") OutlinedTextField(target, { target = it.take(512) },
                    label = { Text("Destino") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (needsQuery) {
                    Text("Profundidade: $hops", fontSize = 12.sp, color = Muted)
                    Slider(value = hops.toFloat(), onValueChange = { hops = it.toInt() },
                        valueRange = 1f..8f, steps = 6)
                }
                if (agent.graphBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (agent.graphError.isNotBlank()) Text(agent.graphError, color = MaterialTheme.colorScheme.error)
                agent.graphResult?.let { result ->
                    val definitions = result.optJSONArray("definitions")
                    val nodes = result.optJSONArray("nodes")
                    val edges = result.optJSONArray("edges")
                    val communities = result.optJSONArray("communities")
                    val path = result.optJSONArray("path")
                    Column(Modifier.heightIn(max = 270.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (result.optBoolean("partial")) Text("Índice parcial ou consulta limitada.", color = Muted, fontSize = 12.sp)
                        if (result.has("files")) Text("${result.optInt("files")} arquivos · ${result.optInt("edges")} relações · ${result.optInt("symbols")} símbolos")
                        if (path != null) Text((0 until path.length()).joinToString(" → ") { path.optString(it) })
                        if (result.has("status")) Text(result.optString("status"), color = Muted)
                        if (result.has("source_candidates")) Text("Origens: " + result.optJSONArray("source_candidates"))
                        if (result.has("target_candidates")) Text("Destinos: " + result.optJSONArray("target_candidates"))
                        if (definitions != null) for (i in 0 until definitions.length()) {
                            val definition = definitions.optJSONObject(i) ?: continue
                            Text(definition.optString("qualified_name"), fontWeight = FontWeight.Medium, fontSize = 13.sp)
                            Text(definition.optString("path") + ":" + definition.optInt("start_line"), color = Muted, fontSize = 11.sp)
                        }
                        for (field in listOf("incoming_references", "references_in_symbol_range")) {
                            val references = result.optJSONArray(field) ?: continue
                            Text(if (field == "incoming_references") "Referências de entrada" else "Referências no símbolo", fontSize = 12.sp)
                            for (i in 0 until references.length()) {
                                val reference = references.optJSONObject(i) ?: continue
                                Text(reference.optString("path") + ":" + reference.optInt("line") + " · " +
                                    reference.optString("target_name"), color = Muted, fontSize = 11.sp)
                            }
                        }
                        if (nodes != null) for (i in 0 until nodes.length()) {
                            val node = nodes.optJSONObject(i) ?: continue
                            Text(node.optString("path"), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text("${node.optInt("incoming")} entradas · ${node.optInt("outgoing")} saídas · ${node.optInt("symbol_count")} símbolos",
                                fontSize = 11.sp, color = Muted)
                        }
                        if (edges != null) for (i in 0 until edges.length()) {
                            val edge = edges.optJSONObject(i) ?: continue
                            val evidence = edge.optJSONObject("evidence")
                            Text(edge.optString("source") + " → " + edge.optString("target"), fontSize = 12.sp)
                            Text("Inferida · " + edge.optString("kind") +
                                (evidence?.let { " · linha " + it.optString("line") } ?: ""),
                                fontSize = 11.sp, color = Muted)
                        }
                        if (communities != null) for (i in 0 until communities.length()) {
                            val group = communities.optJSONObject(i) ?: continue
                            Text("Grupo ${i + 1} · ${group.optInt("size")} arquivos", fontSize = 13.sp)
                            val files = group.optJSONArray("files")
                            if (files != null) Text((0 until files.length()).joinToString("\n") { files.optString(it) }, fontSize = 11.sp, color = Muted)
                        }
                        Text("Relações inferidas pelo índice: confirme no código antes de alterar.", color = Muted, fontSize = 11.sp)
                    }
                }
            }
        }, confirmButton = {
            TextButton(onClick = { agent.queryGraph(action, query, target, hops) },
                enabled = !agent.graphBusy && !agent.busy && (!needsQuery || query.isNotBlank()) &&
                    (action != "path" || target.isNotBlank())) { Text("Consultar") }
        }, dismissButton = { TextButton(onClick = onDismiss) { Text("Fechar") } })
}


@Composable
private fun CapabilityCatalogDialog(agent: AgentViewModel, onSelect: (String) -> Unit, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var prefix by remember { mutableStateOf("kitt://") }
    var offset by remember { mutableStateOf(0) }
    var detail by remember { mutableStateOf(false) }
    fun browse(next: Int = 0) {
        detail = false
        offset = next
        agent.queryCatalog(query, prefix, offset = next)
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Catálogo KITT") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Local · sem chamadas à LLM", color = Muted, fontSize = 12.sp)
                OutlinedTextField(query, { query = it.take(256) }, label = { Text("Pesquisar") },
                    singleLine = true, enabled = !agent.graphBusy, modifier = Modifier.fillMaxWidth())
                Row {
                    TextButton(onClick = { prefix = "kitt://"; browse() }, enabled = !agent.graphBusy) { Text("Tudo") }
                    TextButton(onClick = { prefix = "kitt://tools/"; browse() }, enabled = !agent.graphBusy) { Text("Tools") }
                    TextButton(onClick = { prefix = "kitt://skills/"; browse() }, enabled = !agent.graphBusy) { Text("Skills") }
                }
                if (agent.graphBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (agent.graphError.isNotBlank()) Text(agent.graphError, color = MaterialTheme.colorScheme.error)
                agent.catalogResult?.let { result ->
                    val entries = result.optJSONArray("entries") ?: JSONArray()
                    val next = result.optInt("next_offset", -1)
                    Column(Modifier.heightIn(max = 330.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (entries.length() == 0) Text("Nenhum item encontrado.", color = Muted)
                        for (i in 0 until entries.length()) {
                            val entry = entries.optJSONObject(i) ?: continue
                            val path = entry.optString("path")
                            val kind = entry.optString("kind")
                            val body = entry.opt("body")
                            Text(path.removePrefix("kitt://"), color = Foreground, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            Text(entry.optString("description"), color = Muted, fontSize = 11.sp)
                            if (entry.has("error")) Text(entry.optString("error"), color = MaterialTheme.colorScheme.error, fontSize = 11.sp)
                            if (detail) {
                                if (body != null && body != JSONObject.NULL) SelectionContainer {
                                    Text(body.toString(), color = Foreground, fontSize = 12.sp)
                                }
                                if (entry.has("sha256")) Text("SHA-256: " + entry.optString("sha256"), fontSize = 10.sp, color = Muted)
                            }
                            Row {
                                if (!detail && kind == "skill") TextButton(enabled = !agent.graphBusy,
                                    onClick = { detail = true; agent.queryCatalog(paths = listOf(path)) }) { Text("Ler") }
                                if (kind == "skill") TextButton(enabled = !agent.graphBusy, onClick = {
                                    val name = path.removePrefix("kitt://skills/").removeSuffix("/SKILL.md")
                                    onSelect("/skill:$name ")
                                }) { Text("Usar") }
                                if (kind == "operation") TextButton(enabled = !agent.graphBusy, onClick = {
                                    val op = entry.optString("operation")
                                    val option = agent.slashOptions.firstOrNull { it.command == "/tool:$op" }
                                    if (option != null && op != "vfs.catalog") onSelect(option.insertion)
                                }) { Text("Selecionar") }
                            }
                            HorizontalDivider()
                        }
                        if (!detail && next >= 0) TextButton(onClick = { browse(next) }, enabled = !agent.graphBusy) { Text("Próxima página") }
                        if (detail) TextButton(onClick = { browse(offset) }, enabled = !agent.graphBusy) { Text("Voltar") }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { browse() }, enabled = !agent.graphBusy) { Text("Buscar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Fechar") } })
}


@Composable
private fun WorkspaceBrowser(agent: AgentViewModel, onDismiss: () -> Unit) {
    val expanded = remember { mutableStateListOf<String>() }
    var changedOnly by remember { mutableStateOf(false) }
    val folders = agent.treeFolders
    val changes = agent.fileChanges
    LaunchedEffect(agent.activeProject.id) { agent.refreshWorkspaceTree() }
    LaunchedEffect(agent.busy, agent.treeDirty, agent.browseBusy) {
        if (!agent.busy && agent.treeDirty && !agent.browseBusy) agent.refreshWorkspaceTree(expanded.toList())
    }
    val rows = remember(folders, expanded.toList()) {
        buildList<Pair<WorkspaceEntry, Int>> {
            fun walk(path: String, depth: Int) {
                if (depth > 8) return
                for (entry in folders[path].orEmpty()) {
                    if (size >= 1024) return
                    add(entry to depth)
                    if (entry.directory && entry.path in expanded) walk(entry.path, depth + 1)
                }
            }
            walk("", 0)
        }
    }
    fun markColor(mark: String): Color = when (mark) {
        "A" -> Color(0xFF9FC8AD)
        "M" -> Color(0xFFE3C08F)
        else -> Muted
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(agent.activeProject.name, fontSize = 17.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Workspace privado · alterações verificadas pelo agente", color = Muted, fontSize = 11.sp)
                Row {
                    TextButton(onClick = { changedOnly = false }, enabled = changedOnly) { Text("Árvore") }
                    TextButton(onClick = { changedOnly = true }, enabled = !changedOnly) { Text("Alterações (${changes.size})") }
                    TextButton(enabled = !agent.browseBusy, onClick = {
                        agent.refreshWorkspaceTree(expanded.toList())
                    }) { Text("Atualizar") }
                }
                Text("A criado · M alterado · V verificado", color = Muted, fontSize = 11.sp)
                if (agent.browseBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (agent.browseError.isNotBlank()) Text(agent.browseError, color = MaterialTheme.colorScheme.error)
                LazyColumn(Modifier.heightIn(max = 380.dp).fillMaxWidth()) {
                    if (changedOnly) {
                        if (changes.isEmpty()) item { Text("Nenhuma alteração registrada.", color = Muted) }
                        items(changes.entries.sortedBy { it.key }, key = { it.key }) { (path, mark) ->
                            TextButton(enabled = !agent.browseBusy, onClick = {
                                onDismiss(); agent.previewWorkspace(path)
                            }, modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 4.dp)) {
                                Text(path, fontSize = 12.sp, modifier = Modifier.weight(1f))
                                Text(mark, color = markColor(mark))
                            }
                        }
                    } else {
                        if (rows.isEmpty() && !agent.browseBusy) item { Text("Pasta vazia ou não carregada.", color = Muted) }
                        items(rows, key = { it.first.path }) { (entry, depth) ->
                            val mark = if (entry.directory) {
                                if (changes.keys.any { it.startsWith(entry.path + "/") }) "•" else ""
                            } else changes[entry.path].orEmpty()
                            TextButton(enabled = !agent.browseBusy,
                                onClick = {
                                    if (entry.directory) {
                                        if (entry.path in expanded) expanded.remove(entry.path)
                                        else if (depth < 8) {
                                            expanded.add(entry.path)
                                            if (entry.path !in folders) agent.browseWorkspace(entry.path)
                                        }
                                    } else { onDismiss(); agent.previewWorkspace(entry.path) }
                                }, modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(start = (depth * 12 + 4).dp, end = 4.dp, top = 0.dp, bottom = 0.dp)) {
                                val prefix = if (!entry.directory) "· " else if (entry.path in expanded) "▾ " else "▸ "
                                Text(prefix + entry.path.substringAfterLast('/'), modifier = Modifier.weight(1f),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
                                if (mark.isNotEmpty()) Text(mark, color = markColor(mark), fontSize = 12.sp)
                            }
                        }
                    }
                }
                Text("Histórico de gravações verificadas, não um status Git. Limites: 64 pastas, 512 entradas por pasta.", fontSize = 11.sp, color = Muted)
            }
        }, confirmButton = { TextButton(onClick = onDismiss) { Text("Fechar") } })
}
