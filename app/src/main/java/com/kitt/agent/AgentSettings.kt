package com.kitt.agent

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
    val editable = agent.canChangeProject
    var tab by remember { mutableStateOf(0) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Configurações do agente", fontSize = 17.sp) },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
                Row {
                    TextButton(onClick = { tab = 0 }, enabled = tab != 0) { Text("Autonomia") }
                    TextButton(onClick = { tab = 1 }, enabled = tab != 1) { Text("Plug-ins") }
                }
                if (agent.remoteAgent) Text("Configurações locais; o agente remoto é controlado pelo host.", fontSize = 12.sp)
                if (!editable) Text("Desconecte para modificar configurações.", fontSize = 12.sp)
                if (tab == 0) {
                    for ((mode, title) in listOf("read_only" to "Somente leitura", "supervised" to "Supervisionado")) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = agent.autonomy == mode, onClick = { agent.setAutonomy(mode) }, enabled = editable)
                            Column {
                                Text(title, fontSize = 14.sp)
                                Text(if (mode == "read_only") "Recusa gravações." else "Cada gravação exige aprovação.",
                                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    HorizontalDivider()
                    Text("O perfil Android não autoriza comandos de shell, gravações automáticas ou servidores MCP remotos.", fontSize = 12.sp)
                } else {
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
                }
            }
        }, confirmButton = { TextButton(onClick = onDismiss) { Text("Fechar") } })
}
