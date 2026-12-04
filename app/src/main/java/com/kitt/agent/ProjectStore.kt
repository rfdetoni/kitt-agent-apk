package com.kitt.agent

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class Project(val id: String, val name: String, val tree: String? = null)
data class ImportedProject(val project: Project, val files: Int, val skipped: Int)

internal class ProjectStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("projects", 0)
    private val resolver = context.contentResolver
    private val defaultProject = Project("default", "Projeto padrão")
    fun list(): List<Project> {
        val array = runCatching { JSONArray(prefs.getString("list", "[]")) }.getOrElse { JSONArray() }
        return listOf(defaultProject) + (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val id = item.optString("id")
            if (!id.matches(Regex("[a-f0-9-]{36}"))) return@mapNotNull null
            Project(id, item.optString("name").take(120), item.optString("tree").ifBlank { null })
        }.distinctBy { it.id }
    }
    fun current(): Project = list().firstOrNull { it.id == prefs.getString("active", "default") } ?: defaultProject
    fun root(project: Project): File = if (project.id == "default") File(context.filesDir, "agent")
        else File(context.filesDir, "agent/projects/" + project.id)
    fun select(project: Project) { check(prefs.edit().putString("active", project.id).commit()) }
    private fun save(project: Project) {
        val array = JSONArray()
        (list().filter { it.id != "default" && it.id != project.id } + project).forEach {
            array.put(JSONObject().put("id", it.id).put("name", it.name).put("tree", it.tree ?: ""))
        }
        check(prefs.edit().putString("list", array.toString()).putString("active", project.id).commit())
    }
    fun create(name: String): Project {
        require(name.trim().length in 1..80) { "Informe um nome válido." }
        require(list().size < 50) { "Limite de 50 projetos." }
        val project = Project(UUID.randomUUID().toString(), name.trim())
        check(root(project).resolve("workspace").mkdirs()) { "Não foi possível criar pasta." }
        save(project)
        return project
    }
    private data class Entry(val id: String, val name: String, val mime: String)
    private fun children(tree: Uri, parentId: String): List<Entry> {
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        return resolver.query(uri, columns, null, null, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    check(size < 1024) { "Pasta muito grande. Selecione uma subpasta." }
                    add(Entry(cursor.getString(0), cursor.getString(1), cursor.getString(2)))
                }
            }
        } ?: error("Pasta indisponível.")
    }
    private fun validComponent(name: String): Boolean =
        name.length in 1..120 && WorkspaceFiles.validWorkspacePath(name) &&
        !name.contains('/') && !name.contains('\u0000') &&
        name.lowercase() !in setOf("node_modules", "build", "dist", "target", "venv", "__pycache__")
    fun importTree(tree: Uri): ImportedProject {
        require(tree.scheme == "content" && DocumentsContract.isTreeUri(tree)) { "Selecione uma pasta." }
        list().firstOrNull { it.tree == tree.toString() }?.let {
            select(it)
            return ImportedProject(it, 0, 0)
        }
        require(list().size < 50) { "Limite de 50 projetos." }
        // Persist only the permission actually granted by the system picker.
        resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // Some providers grant only read access. Local projects still work.
        runCatching { resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val document = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
        val name = resolver.query(document, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }?.take(120) ?: "Projeto importado"
        val project = Project(UUID.randomUUID().toString(), name, tree.toString())
        val workspace = root(project).resolve("workspace")
        check(workspace.mkdirs())
        var files = 0
        var skipped = 0
        var total = 0L
        var visited = 0
        val seen = mutableSetOf<String>()
        fun walk(parent: String, destination: File, depth: Int) {
            if (depth > 8 || !seen.add(parent)) { skipped++; return }
            for (entry in children(tree, parent)) {
                if (++visited > 2048) error("Limite de itens atingido; escolha uma pasta menor.")
                if (!validComponent(entry.name)) { skipped++; continue }
                val target = destination.resolve(entry.name)
                if (target.exists()) { skipped++; continue }
                if (entry.mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    check(target.mkdir())
                    walk(entry.id, target, depth + 1)
                } else {
                    if (files >= 128 || total >= 16L * 1024 * 1024) { skipped++; continue }
                    if (runCatching { WorkspaceFiles.checkedName(entry.name) }.isFailure) { skipped++; continue }
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, entry.id)
                    val bytes = try {
                        resolver.openInputStream(uri)?.use { WorkspaceFiles.readText(it) } ?: error("Arquivo indisponível")
                    } catch (_: Exception) { skipped++; continue }
                    if (total + bytes.size > 16L * 1024 * 1024) { skipped++; continue }
                    target.writeBytes(bytes)
                    total += bytes.size
                    files++
                }
            }
        }
        try {
            walk(rootId, workspace, 0)
            save(project)
            return ImportedProject(project, files, skipped)
        } catch (e: Exception) {
            root(project).deleteRecursively()
            throw e
        }
    }

    /** Explicit publication of a new file. Never overwrite an existing document. */
    fun publishNew(project: Project, path: String, bytes: ByteArray) {
        require(WorkspaceFiles.validWorkspacePath(path) && bytes.size <= WorkspaceFiles.MAX_BYTES)
        val tree = Uri.parse(project.tree ?: error("Projeto sem pasta externa."))
        check(resolver.persistedUriPermissions.any { it.uri == tree && it.isWritePermission }) {
            "A pasta não concedeu acesso de gravação."
        }
        val parts = path.split('/')
        require(parts.all(::validComponent))
        var parent = DocumentsContract.getTreeDocumentId(tree)
        for (part in parts.dropLast(1)) {
            val matching = children(tree, parent).filter { it.name == part }
            check(matching.size <= 1) { "Pasta ambígua." }
            if (matching.isEmpty()) {
                val created = DocumentsContract.createDocument(resolver,
                    DocumentsContract.buildDocumentUriUsingTree(tree, parent),
                    DocumentsContract.Document.MIME_TYPE_DIR, part) ?: error("Não foi possível criar pasta.")
                parent = DocumentsContract.getDocumentId(created)
            } else {
                check(matching[0].mime == DocumentsContract.Document.MIME_TYPE_DIR)
                parent = matching[0].id
            }
        }
        val name = parts.last()
        check(children(tree, parent).none { it.name == name }) {
            "Arquivo já existe na pasta original. Use Salvar cópia para escolher o destino explicitamente."
        }
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(tree, parent)
        val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
        val created = DocumentsContract.createDocument(resolver, parentUri, mime, name)
            ?: error("Não foi possível criar documento.")
        try {
            val actualName = resolver.query(created, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
            check(actualName == name) { "O provedor alterou o nome; publicação recusada." }
            resolver.openOutputStream(created, "wt")?.use { it.write(bytes) } ?: error("Destino indisponível.")
            val actual = resolver.openInputStream(created)?.use { WorkspaceFiles.readText(it) } ?: error("Verificação indisponível.")
            check(actual.contentEquals(bytes)) { "Conteúdo publicado não corresponde ao original." }
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, created) }
            throw e
        }
    }
}
