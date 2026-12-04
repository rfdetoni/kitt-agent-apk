package com.kitt.agent

import android.os.Bundle
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.platform.LocalContext
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.background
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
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
            )) {
                AgentScreen(agent)
            }
        }
    }
}

@Composable
private fun AgentScreen(agent: AgentViewModel) {
    val context = LocalContext.current
    var input by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    val messages = agent.messages
    var showDiagnostic by remember { mutableStateOf(false) }
    var showModelPicker by remember { mutableStateOf(false) }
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
    val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { agent.importFiles(it) }
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { agent.finishExport(it) }
    agent.pendingFileApproval?.let { approval ->
        AlertDialog(onDismissRequest = { agent.decideFileApproval(false) },
            title = { Text("Autorizar gravação?") },
            text = {
                Column {
                    Text(approval.path, fontWeight = FontWeight.Medium)
                    Text("O agente gravará exatamente este conteúdo no workspace privado. Um arquivo existente poderá ser substituído.", color = Muted, fontSize = 12.sp)
                    SelectionContainer {
                        Text(approval.content, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                            modifier = Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()))
                    }
                }
            },
            confirmButton = { TextButton(onClick = { agent.decideFileApproval(true) }) { Text("Autorizar uma vez") } },
            dismissButton = { TextButton(onClick = { agent.decideFileApproval(false) }) { Text("Recusar") } })
    }
    agent.preview?.let { (name, contents) ->
        AlertDialog(onDismissRequest = agent::closePreview, title = { Text(name) },
            text = {
                SelectionContainer {
                    Text(contents, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                        modifier = Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()))
                }
            }, confirmButton = {
                if (agent.verifiedFiles.any { it.path == name }) {
                    TextButton(onClick = {
                        if (agent.prepareExport(name)) exportPicker.launch(name.substringAfterLast('/'))
                    }) { Text("Salvar cópia") }
                } else TextButton(onClick = { copyReport(contents) }) { Text("Copiar") }
            }, dismissButton = { TextButton(onClick = agent::closePreview) { Text("Fechar") } })
    }
    LaunchedEffect(messages.size, messages.lastOrNull()?.text?.length) {
        if (messages.isNotEmpty() && (!list.canScrollForward || agent.busy))
            list.scrollToItem(messages.lastIndex)
    }
    Column(Modifier.fillMaxSize().background(Background).systemBarsPadding().imePadding().padding(16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("KITT", color = Foreground, fontSize = 25.sp, fontWeight = FontWeight.SemiBold)
                SelectionContainer { Text(agent.status, color = Muted, fontSize = 12.sp) }
            }
            if (agent.connected) {
                if (!agent.remoteAgent) TextButton(onClick = agent::newSession, enabled = !agent.busy) { Text("Novo") }
                TextButton(onClick = agent::disconnect) { Text("Sair") }
            } else if (agent.starting) TextButton(onClick = agent::disconnect) { Text("Cancelar") }
        }
        agent.diagnostic?.let { report ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { showDiagnostic = true }) { Text("Detalhes do erro") }
                TextButton(onClick = { copyReport(report) }) { Text("Copiar erro") }
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Color(0xFF414952))
        if (!agent.connected && !agent.starting) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
            Text("Provedor de modelo ou agente", fontSize = 20.sp, fontWeight = FontWeight.Medium)
            Text("Runtime local · APIs oficiais e gateways HTTPS", color = Muted, fontSize = 13.sp)
            Spacer(Modifier.height(16.dp))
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
            if (agent.discoveredModels.isEmpty()) {
                Text("Busque os modelos disponíveis para selecionar.", color = Muted, fontSize = 12.sp)
            }
            }
            Text("Credenciais de acesso ficam somente nesta sessão. O endpoint receberá os prompts do agente.",
                color = Muted, fontSize = 12.sp, modifier = Modifier.padding(vertical = 12.dp))
            Button(agent::connect, enabled = agent.provider != null && (agent.remoteAgent || agent.model in agent.discoveredModels) && !agent.importing &&
                !agent.discovering && !agent.signingIn && agent.hasCredential, modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(6.dp)) { Text(if (agent.remoteAgent) "Conectar agente Antigravity" else "Conectar") }
            Spacer(Modifier.height(12.dp))
            Text(if (agent.remoteAgent) "O agente opera no workspace do host segundo as regras do Antigravity. Solicitações de permissão são recusadas; permissões previamente autorizadas no host continuam válidas. Arquivos locais não são enviados." else "Workspace privado: leitura e gravação mediante aprovação explícita; sem shell ou acesso amplo ao aparelho.",
                color = Muted, fontSize = 12.sp)
            if (!agent.remoteAgent) {
            HorizontalDivider(Modifier.padding(vertical = 16.dp), color = Color(0xFF414952))
            Text("Arquivos do workspace", fontSize = 20.sp, fontWeight = FontWeight.Medium)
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
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (messages.isEmpty()) item {
                    Text("Como posso ajudar?", fontSize = 20.sp, color = Foreground)
                    Text("O agente está conectado. Envie uma tarefa.", color = Muted)
                }
                itemsIndexed(messages) { _, message ->
                    Column(Modifier.fillMaxWidth().background(Surface, RoundedCornerShape(5.dp)).padding(12.dp)) {
                        Text(message.role, color = Accent, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(5.dp))
                        SelectionContainer { Text(message.text, color = Foreground, fontSize = 15.sp) }
                    }
                }
            }
            if (!agent.remoteAgent && agent.verifiedFiles.isNotEmpty()) {
                var showFiles by remember { mutableStateOf(false) }
                TextButton(onClick = { showFiles = true }) {
                    Text("Arquivos verificados (${agent.verifiedFiles.size})")
                }
                if (showFiles) AlertDialog(onDismissRequest = { showFiles = false },
                    title = { Text("Arquivos gravados") },
                    text = {
                        LazyColumn(Modifier.heightIn(max = 320.dp)) {
                            items(agent.verifiedFiles, key = { it.path }) { file ->
                                TextButton(onClick = { showFiles = false; agent.previewVerifiedFile(file.path) }) {
                                    Text(file.path + " · " + file.bytes + " bytes")
                                }
                            }
                        }
                    }, confirmButton = { TextButton(onClick = { showFiles = false }) { Text("Fechar") } })
            }
            if (agent.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.Bottom) {
                OutlinedTextField(input, { input = it }, modifier = Modifier.weight(1f),
                    placeholder = { Text("Digite uma tarefa") }, maxLines = 5)
                Spacer(Modifier.width(8.dp))
                if (agent.busy) OutlinedButton(agent::cancel) { Text("Parar") }
                else Button(onClick = { agent.send(input); input = "" },
                    enabled = input.isNotBlank() && input.toByteArray().size <= 65536,
                    shape = RoundedCornerShape(6.dp)) { Text("Enviar") }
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
