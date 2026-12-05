package com.kitt.agent

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.security.MessageDigest
import android.util.AtomicFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption

data class Project(val id: String, val name: String, val tree: String? = null)
data class ImportedProject(val project: Project, val files: Int, val skipped: Int)
data class RefreshResult(val updated: Int, val unchanged: Int, val conflicts: Int, val skipped: Int, val localChanges: Int = 0, val externalMissing: Int = 0)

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
    private fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun baselineFile(project: Project) = AtomicFile(root(project).resolve("external-baseline.json"))

    private fun baseline(project: Project): JSONObject {
        val file = baselineFile(project)
        if (!file.baseFile.exists()) return JSONObject()
        return file.openRead().use {
            // Bounded metadata outside the workspace; invalid state fails closed.
            JSONObject(WorkspaceFiles.readText(it).toString(Charsets.UTF_8))
        }
    }

    private fun saveBaseline(project: Project, state: JSONObject) {
        val file = baselineFile(project)
        val bytes = state.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= WorkspaceFiles.MAX_BYTES) { "Limite de metadados de sincronização." }
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    private fun safeLocal(workspace: File, relative: String): File {
        require(WorkspaceFiles.validWorkspacePath(relative)) { "Caminho inválido." }
        val target = workspace.resolve(relative)
        check(target.canonicalFile == target.absoluteFile &&
            target.canonicalFile.toPath().startsWith(workspace.toPath())) { "Caminho não autorizado." }
        return target
    }

    /** Refresh a private snapshot only while disconnected. No deletion, no overwrite of local edits. */
    fun refresh(project: Project): RefreshResult {
        val tree = Uri.parse(project.tree ?: error("Projeto sem pasta externa."))
        val workspace = root(project).resolve("workspace").canonicalFile
        check(workspace.isDirectory)
        val state = baseline(project)
        var updated = 0
        var unchanged = 0
        var conflicts = 0
        var localChanges = 0
        var externalMissing = 0
        var skipped = 0
        var visited = 0
        var count = 0
        var total = 0L
        val seen = mutableSetOf<String>()
        fun walk(parent: String, prefix: String, depth: Int) {
            if (depth > 8 || !seen.add(parent)) { skipped++; return }
            val entries = children(tree, parent)
            val ambiguous = entries.groupingBy { it.name }.eachCount()
            // A successful directory listing is evidence of absence only for
            // its immediate children. Do not infer deletion from a skipped,
            // inaccessible, or unvisited directory.
            val keyPrefix = if (prefix.isEmpty()) "" else "$prefix/"
            val knownPaths = state.keys()
            while (knownPaths.hasNext()) {
                val relative = knownPaths.next()
                if (!relative.startsWith(keyPrefix)) continue
                val child = relative.removePrefix(keyPrefix).substringBefore('/')
                if (child.isNotEmpty() && child !in ambiguous) externalMissing++
            }
            for (entry in entries) {
                if (++visited > 2048) { skipped++; return }
                if ((ambiguous[entry.name] ?: 0) > 1) { conflicts++; continue }
                if (!validComponent(entry.name)) { skipped++; continue }
                val relative = if (prefix.isEmpty()) entry.name else "$prefix/${entry.name}"
                val target = try { safeLocal(workspace, relative) } catch (_: Exception) { conflicts++; continue }
                if (entry.mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    if ((!target.exists() && !target.mkdir()) || !target.isDirectory) { conflicts++; continue }
                    walk(entry.id, relative, depth + 1)
                    continue
                }
                if (++count > 128 || total >= 16L * 1024 * 1024 ||
                    runCatching { WorkspaceFiles.checkedName(entry.name) }.isFailure) { skipped++; continue }
                val bytes = try {
                    resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, entry.id))
                        ?.use { WorkspaceFiles.readText(it) } ?: error("Documento indisponível.")
                } catch (_: Exception) { skipped++; continue }
                total += bytes.size
                if (total > 16L * 1024 * 1024) { skipped++; continue }
                val remoteHash = digest(bytes)
                val previous = state.optString(relative)
                if (target.exists()) {
                    if (!target.isFile) { conflicts++; continue }
                    val localHash = try { target.inputStream().use { digest(WorkspaceFiles.readText(it)) } }
                        catch (_: Exception) { conflicts++; continue }
                    if (localHash == remoteHash) {
                        unchanged++
                        state.put(relative, remoteHash)
                        continue
                    }
                    if (previous.isNotBlank() && remoteHash == previous) {
                        localChanges++
                        continue
                    }
                    if (localHash != previous || previous.isBlank()) { conflicts++; continue }
                } else if (previous.isNotBlank()) {
                    // Preserve intentional local deletions, distinguishing concurrent changes.
                    if (remoteHash == previous) localChanges++ else conflicts++
                    continue
                }
                val temporary = File.createTempFile(".refresh-", ".tmp", target.parentFile)
                try {
                    temporary.outputStream().use { it.write(bytes); it.fd.sync() }
                    if (target.exists()) {
                        // Private workspace, with agent disconnected. Recheck before replace.
                        val current = target.inputStream().use { digest(WorkspaceFiles.readText(it)) }
                        if (current != previous) { conflicts++; continue }
                        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    } else {
                        Files.move(temporary.toPath(), target.toPath())
                    }
                    state.put(relative, remoteHash)
                    updated++
                } finally {
                    temporary.delete()
                }
            }
        }
        try {
            walk(DocumentsContract.getTreeDocumentId(tree), "", 0)
        } finally {
            // Persist successful updates even if a subsequent provider request fails.
            saveBaseline(project, state)
        }
        return RefreshResult(updated, unchanged, conflicts, skipped, localChanges, externalMissing)
    }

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
        val state = JSONObject()
        var files = 0
        var skipped = 0
        var total = 0L
        var visited = 0
        val seen = mutableSetOf<String>()
        fun walk(parent: String, destination: File, depth: Int) {
            if (depth > 8 || !seen.add(parent)) { skipped++; return }
            val entries = children(tree, parent)
            val ambiguous = entries.groupingBy { it.name }.eachCount().filterValues { it > 1 }.keys
            for (entry in entries) {
                if (++visited > 2048) error("Limite de itens atingido; escolha uma pasta menor.")
                if (!validComponent(entry.name) || entry.name in ambiguous) { skipped++; continue }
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
                    state.put(target.relativeTo(workspace).invariantSeparatorsPath, digest(bytes))
                    total += bytes.size
                    files++
                }
            }
        }
        try {
            walk(rootId, workspace, 0)
            saveBaseline(project, state)
            save(project)
            return ImportedProject(project, files, skipped)
        } catch (e: Exception) {
            root(project).deleteRecursively()
            throw e
        }
    }

    private fun backupFile(project: Project, path: String): AtomicFile {
        require(WorkspaceFiles.validWorkspacePath(path))
        val directory = root(project).resolve("external-backups")
        check(directory.mkdirs() || directory.isDirectory)
        check(directory.canonicalFile == directory.absoluteFile)
        return AtomicFile(directory.resolve(digest(path.toByteArray(Charsets.UTF_8)) + ".bak"))
    }

    fun readBackup(project: Project, path: String): ByteArray =
        backupFile(project, path).openRead().use { WorkspaceFiles.readText(it) }

    private fun saveBackup(project: Project, path: String, bytes: ByteArray) {
        val backup = backupFile(project, path)
        check(backup.baseFile.exists() || backup.baseFile.parentFile?.listFiles().orEmpty().size < 128) {
            "Limite de backups atingido; publicação recusada."
        }
        val stream = backup.startWrite()
        try {
            stream.write(bytes)
            backup.finishWrite(stream)
        } catch (e: Exception) {
            backup.failWrite(stream)
            throw e
        }
        check(readBackup(project, path).contentEquals(bytes)) { "Backup não verificado." }
    }

    /** Explicit publication; existing files need consent, matching baseline and a verified backup. */
    fun publishNew(project: Project, path: String, bytes: ByteArray, replaceExisting: Boolean = false) {
        require(WorkspaceFiles.validWorkspacePath(path) && bytes.size <= WorkspaceFiles.MAX_BYTES)
        val workspace = root(project).resolve("workspace").canonicalFile
        val local = safeLocal(workspace, path)
        check(local.isFile && local.inputStream().use { WorkspaceFiles.readText(it) }.contentEquals(bytes)) {
            "O arquivo local mudou desde a visualização. Abra novamente antes de publicar."
        }
        val tree = Uri.parse(project.tree ?: error("Projeto sem pasta externa."))
        check(resolver.persistedUriPermissions.any { it.uri == tree && it.isWritePermission }) {
            "A pasta não concedeu acesso de gravação."
        }
        val parts = path.split('/')
        require(parts.all(::validComponent))
        WorkspaceFiles.checkedName(parts.last())
        val state = baseline(project)
        var parent = DocumentsContract.getTreeDocumentId(tree)
        for (part in parts.dropLast(1)) {
            val matching = children(tree, parent).filter { it.name == part }
            check(matching.size <= 1) { "Pasta ambígua." }
            if (matching.isEmpty()) {
                check(!state.has(path)) { "A pasta original desapareceu; atualize antes de publicar." }
                val created = DocumentsContract.createDocument(resolver,
                    DocumentsContract.buildDocumentUriUsingTree(tree, parent),
                    DocumentsContract.Document.MIME_TYPE_DIR, part) ?: error("Não foi possível criar pasta.")
                val createdId = DocumentsContract.getDocumentId(created)
                val observed = children(tree, parent).filter { it.name == part }
                check(observed.size == 1 && observed.single().id == createdId && observed.single().mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    "O provedor alterou a pasta criada; publicação interrompida."
                }
                parent = createdId
            } else {
                check(matching[0].mime == DocumentsContract.Document.MIME_TYPE_DIR)
                parent = matching[0].id
            }
        }
        val name = parts.last()
        val matching = children(tree, parent).filter { it.name == name }
        check(matching.size <= 1) { "Destino ambíguo." }
        if (matching.isNotEmpty()) {
            check(replaceExisting) { "Arquivo existente. Autorize a atualização com backup." }
            check(matching.single().mime != DocumentsContract.Document.MIME_TYPE_DIR)
            val uri = DocumentsContract.buildDocumentUriUsingTree(tree, matching.single().id)
            val previous = resolver.openInputStream(uri)?.use { WorkspaceFiles.readText(it) }
                ?: error("Original indisponível.")
            val expected = state.optString(path)
            if (previous.contentEquals(bytes)) {
                state.put(path, digest(bytes))
                saveBaseline(project, state)
                return
            }
            check(expected.isNotBlank() && digest(previous) == expected) {
                "Conflito: arquivo externo mudou ou não possui baseline. Original preservado."
            }
            saveBackup(project, path, previous)
            val currentEntries = children(tree, parent).filter { it.name == name }
            check(currentEntries.size == 1 && currentEntries.single().id == matching.single().id) {
                "Destino mudou durante a preparação."
            }
            val current = resolver.openInputStream(uri)?.use { WorkspaceFiles.readText(it) }
                ?: error("Original indisponível.")
            check(current.contentEquals(previous)) { "Original mudou durante a preparação." }
            check(local.inputStream().use { WorkspaceFiles.readText(it) }.contentEquals(bytes)) {
                "Arquivo local mudou desde a visualização."
            }
            // SAF has no portable atomic compare-and-swap. Never blindly restore
            // over a possibly concurrent external edit if writing fails.
            try {
                resolver.openOutputStream(uri, "wt")?.use { it.write(bytes) }
                    ?: error("Destino indisponível.")
                val actual = resolver.openInputStream(uri)?.use { WorkspaceFiles.readText(it) }
                    ?: error("Verificação indisponível.")
                check(actual.contentEquals(bytes)) { "Conteúdo externo não corresponde ao aprovado." }
                state.put(path, digest(bytes))
                saveBaseline(project, state)
            } catch (e: Exception) {
                throw IllegalStateException("Publicação não confirmada. Backup recuperável na visualização do arquivo.", e)
            }
            return
        }
        check(!state.has(path)) { "Original removido externamente; atualização recusada." }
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
        state.put(path, digest(bytes))
        saveBaseline(project, state)
    }
}
