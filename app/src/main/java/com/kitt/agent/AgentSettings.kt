package com.kitt.agent

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val MobilePlugins = linkedMapOf(
    "kitt-project-intel" to "Inteligência do projeto",
    "kitt-dependency-audit" to "Auditoria de dependências",
    "kitt-openapi" to "Contratos OpenAPI",
    "kitt-test-impact" to "Impacto de testes",
    "kitt-quality-report" to "Relatório de qualidade"
)
data class MobilePlugin(val name: String, val description: String, val active: Boolean)

@Composable
internal fun AgentSettingsDialog(agent: AgentViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val editable = agent.canChangeProject
    fun openDownload(url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(context, "Nenhum navegador disponível.", Toast.LENGTH_SHORT).show()
        }
    }
    var tab by remember { mutableStateOf(0) }
    var confirmAutonomy by remember { mutableStateOf(false) }
    if (confirmAutonomy) AlertDialog(onDismissRequest = { confirmAutonomy = false },
        title = { Text("Permissão total no projeto?") },
        text = { Text("O agente poderá criar e substituir arquivos do workspace privado sem confirmação individual. A publicação na pasta original continua supervisionada. O acesso ao restante do Android permanece bloqueado.") },
        confirmButton = { TextButton(onClick = { agent.updateAutonomy("autonomous"); confirmAutonomy = false }, enabled = editable) { Text("Ativar permissão total") } },
        dismissButton = { TextButton(onClick = { confirmAutonomy = false }) { Text("Cancelar") } })
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Configurações do agente", fontSize = 17.sp) },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
                Row {
                    TextButton(onClick = { tab = 0 }, enabled = tab != 0) { Text("Autonomia") }
                    TextButton(onClick = { tab = 1 }, enabled = tab != 1) { Text("Plug-ins") }
                    TextButton(onClick = { tab = 2 }, enabled = tab != 2) { Text("Downloads") }
                }
                if (agent.remoteAgent) Text("Configurações locais; o agente remoto é controlado pelo host.", fontSize = 12.sp)
                if (!editable) Text("Desconecte para modificar configurações.", fontSize = 12.sp)
                if (tab == 0) {
                    for ((mode, title) in listOf("read_only" to "Somente leitura", "supervised" to "Supervisionado", "autonomous" to "Permissão total")) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = agent.autonomy == mode, onClick = { if (mode == "autonomous" && agent.autonomy != mode) confirmAutonomy = true else agent.updateAutonomy(mode) }, enabled = editable)
                            Column {
                                Text(title, fontSize = 14.sp)
                                Text(when (mode) {
                                    "read_only" -> "Recusa gravações."
                                    "autonomous" -> "Cria e modifica arquivos sem aprovação individual."
                                    else -> "Cada gravação exige aprovação."
                                },
                                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    HorizontalDivider()
                    Text("Permissão total vale para os arquivos autorizados do projeto. Shell, servidores MCP remotos e publicação externa automática continuam bloqueados.", fontSize = 12.sp)
                } else if (tab == 1) {
                    Text("Plug-ins internos permitidos · aplicados na próxima conexão. Não ampliam a superfície de ferramentas do agente.", fontSize = 12.sp)
                    for ((name, label) in MobilePlugins) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(label, fontSize = 13.sp)
                                val info = agent.pluginInventory.firstOrNull { it.name == name }
                                Text(if (info != null) { if (info.active) "Carregado" else "Não carregado" } else name,
                                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(checked = name in agent.selectedPlugins, onCheckedChange = { agent.setPlugin(name, it) }, enabled = editable)
                        }
                    }
                    val unavailable = agent.pluginInventory.filter { it.name !in MobilePlugins }
                    if (unavailable.isNotEmpty()) {
                        HorizontalDivider()
                        Text("Outros plug-ins (bloqueados no perfil Android)", fontSize = 12.sp)
                        for (plugin in unavailable) Text(plugin.name, fontSize = 11.sp)
                    }
                } else {
                    Text("Versões oficiais · GitHub", fontSize = 14.sp)
                    Text("O repositório é privado. Entre no GitHub pelo navegador com uma conta autorizada.", fontSize = 12.sp)
                    TextButton(onClick = { openDownload("https://github.com/rfdetoni/kitt-agent-apk/releases/latest") }, modifier = Modifier.fillMaxWidth()) { Text("Última versão estável") }
                    Text("Release assinada, quando publicada. Se não existir, consulte as releases.", fontSize = 11.sp)
                    TextButton(onClick = { openDownload("https://github.com/rfdetoni/kitt-agent-apk/releases") }, modifier = Modifier.fillMaxWidth()) { Text("Todas as releases") }
                    HorizontalDivider()
                    TextButton(onClick = { openDownload("https://github.com/rfdetoni/kitt-agent-apk/actions/workflows/android.yml") }, modifier = Modifier.fillMaxWidth()) { Text("Último APK debug disponível") }
                    Text("Abra a execução bem-sucedida mais recente e baixe o artefato kitt-agent-debug-arm64-v8a (ou x86_64 no emulador). O GitHub pode fornecer um ZIP com o APK.", fontSize = 11.sp)
                    Text("Debug e estável podem ter assinaturas diferentes. Não há instalação automática, nem download com credenciais do agente.", fontSize = 11.sp)
                }
            }
        }, confirmButton = { TextButton(onClick = onDismiss) { Text("Fechar") } })
}
