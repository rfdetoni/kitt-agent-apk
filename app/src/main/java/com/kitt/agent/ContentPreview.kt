package com.kitt.agent

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayInputStream

// Small native Markdown subset: no links, images, HTML execution or network.
// Bounded input; larger documents retain their source view.
private val inlinePattern = Regex("`[^`\\n]+`|\\*\\*[^*\\n]+\\*\\*|\\*[^*\\n]+\\*")
private val headingPattern = Regex("^#{1,6}\\s+")

@Composable
internal fun MarkdownText(source: String, modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val codeBackground = MaterialTheme.colorScheme.surfaceVariant
    val rendered = remember(source, color, muted, codeBackground) {
        buildAnnotatedString {
            var fenced = false
            source.lineSequence().forEachIndexed { index, line ->
                if (index > 0) append("\n")
                if (line.trimStart().startsWith("```")) {
                    fenced = !fenced
                    withStyle(SpanStyle(color = muted, fontFamily = FontFamily.Monospace, fontSize = 11.sp)) {
                        append(line.trimStart().removePrefix("```"))
                    }
                } else if (fenced) {
                    withStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                        background = codeBackground)) { append(line) }
                } else {
                    val heading = headingPattern.find(line)
                    val body = if (heading != null) line.substring(heading.range.last + 1)
                        else if (line.startsWith("- ") || line.startsWith("* ")) "• " + line.drop(2)
                        else line
                    val base = if (heading != null) SpanStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        else SpanStyle(color = color)
                    withStyle(base) {
                        var cursor = 0
                        for (match in inlinePattern.findAll(body)) {
                            append(body.substring(cursor, match.range.first))
                            val token = match.value
                            when {
                                token.startsWith("`") -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace,
                                    background = codeBackground)) { append(token.drop(1).dropLast(1)) }
                                token.startsWith("**") -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                                    append(token.drop(2).dropLast(2))
                                }
                                else -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(token.drop(1).dropLast(1)) }
                            }
                            cursor = match.range.last + 1
                        }
                        append(body.substring(cursor))
                    }
                }
            }
        }
    }
    Text(rendered, modifier = modifier, color = color, fontSize = 14.sp, lineHeight = 20.sp)
}

@Composable
internal fun DiffPreview(diff: PreviewDiff) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("+${diff.additions} / −${diff.removals} linhas" +
            if (diff.abbreviated) " · comparação abreviada" else "", fontSize = 12.sp)
        if (diff.lines.isEmpty()) Text("Nenhuma alteração textual.", fontSize = 12.sp)
        SelectionContainer {
            LazyColumn(Modifier.heightIn(max = 350.dp).fillMaxWidth()) {
                items(diff.lines) { line ->
                    val background = when (line.type) {
                        '+' -> Color(0xFF293B32)
                        '-' -> Color(0xFF432F34)
                        else -> Color.Transparent
                    }
                    Text("${line.type} ${line.text}", fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp, color = Color(0xFFD7DCE2),
                        modifier = Modifier.fillMaxWidth().background(background).padding(3.dp))
                }
            }
        }
    }
}

@Composable
internal fun FileContentPreview(name: String, contents: String, diff: PreviewDiff? = null) {
    val markdown = name.endsWith(".md", ignoreCase = true)
    val html = name.endsWith(".html", ignoreCase = true) || name.endsWith(".htm", ignoreCase = true)
    var rendered by remember(name, contents) { mutableStateOf(markdown && contents.length <= 65536) }
    var showDiff by remember(name, contents) { mutableStateOf(false) }
    Column {
        if (diff != null || ((markdown || html) && contents.length <= 65536)) {
            Row {
                TextButton(onClick = { rendered = false; showDiff = false }, enabled = rendered || showDiff) { Text("Código") }
                if ((markdown || html) && contents.length <= 65536)
                    TextButton(onClick = { rendered = true; showDiff = false }, enabled = !rendered || showDiff) { Text("Visualizar") }
                if (diff != null) TextButton(onClick = { showDiff = true }, enabled = !showDiff) { Text("Diff") }
            }
        }
        if (showDiff && diff != null) {
            Text("Última gravação verificada nesta sessão", fontSize = 11.sp)
            DiffPreview(diff)
        } else if (rendered && html) {
            Text("Preview estático · scripts, navegação e rede bloqueados", fontSize = 11.sp)
            key(name, contents) { OfflineHtmlPreview(contents) }
        } else SelectionContainer {
            val modifier = Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())
            if (rendered && markdown) MarkdownText(contents, modifier)
            else Text(contents, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = modifier)
        }
    }
}

@Suppress("SetJavaScriptEnabled")
@Composable
private fun OfflineHtmlPreview(contents: String) {
    // Create only on explicit preview. No bridge, credentials or workspace URL.
    AndroidView(
        modifier = Modifier.fillMaxWidth().height(320.dp),
        factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = false
                settings.domStorageEnabled = false
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.blockNetworkLoads = true
                settings.blockNetworkImage = true
                settings.javaScriptCanOpenWindowsAutomatically = false
                settings.setSupportMultipleWindows(false)
                settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                setDownloadListener { _, _, _, _, _ -> }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                        WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
                }
                // Use a data document, never an http/file/content base URL.
                loadData(android.util.Base64.encodeToString(contents.toByteArray(Charsets.UTF_8),
                    android.util.Base64.NO_WRAP), "text/html", "base64")
            }
        },
        onReset = null,
        onRelease = { view -> view.stopLoading(); view.destroy() },
        update = {}
    )
}
