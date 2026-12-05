package com.kitt.agent

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Files

data class ImportedFile(val name: String, val bytes: Long)
data class WorkspaceEntry(val path: String, val directory: Boolean, val bytes: Long)

internal class WorkspaceFiles(private val root: File) {
    companion object {
        const val MAX_FILES = 64
        const val MAX_BYTES = 256 * 1024
        private val extensions = setOf(
            "txt", "md", "java", "kt", "kts", "rs", "go", "py", "js", "jsx", "ts",
            "tsx", "html", "css", "scss", "json", "xml", "yaml", "yml", "toml",
            "sql", "c", "h", "cpp", "hpp", "cs", "swift", "dart", "sh", "gradle",
            "properties", "csv", "pas", "dfm"
        )

        internal fun validWorkspacePath(path: String): Boolean =
            path.length in 1..1024 && !path.contains('\\') && !path.contains(':') &&
                path.split('/').all { it.isNotEmpty() && !it.startsWith(".") && '\u0000' !in it }

        internal fun checkedName(raw: String): String {
            require(raw.length in 1..120 && !raw.startsWith(".") &&
                raw.matches(Regex("[A-Za-z0-9][A-Za-z0-9._ -]*")) && !raw.contains("..")) {
                "Nome de arquivo inválido."
            }
            require(raw.substringAfterLast('.', "").lowercase() in extensions) {
                "Formato de arquivo não aceito."
            }
            return raw
        }

        internal fun readText(input: InputStream): ByteArray {
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                check(count > 0) { "Leitura sem progresso." }
                require(output.size() + count <= MAX_BYTES) { "Arquivo excede 256 KiB." }
                output.write(buffer, 0, count)
            }
            val data = output.toByteArray()
            require(data.none { it == 0.toByte() }) { "Arquivo binário não aceito." }
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(data))
            return data
        }
    }

    private fun directory(): File {
        val dir = root.canonicalFile.resolve("imports")
        check(dir.mkdirs() || dir.isDirectory) { "Workspace indisponível." }
        check(dir.canonicalFile == dir.absoluteFile) { "Diretório inválido." }
        return dir
    }

    fun list(): List<ImportedFile> = directory().listFiles().orEmpty()
        .filter { it.isFile && it.canonicalFile == it.absoluteFile && !it.name.startsWith(".") }
        .sortedBy { it.name.lowercase() }
        .map { ImportedFile(it.name, it.length()) }

    fun import(resolver: ContentResolver, uri: Uri): ImportedFile {
        require(uri.scheme == "content") { "Selecione um documento do Android." }
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            } ?: error("Documento sem nome.")
        val safe = checkedName(name)
        require(list().size < MAX_FILES) { "Limite de 64 arquivos por workspace." }
        val dir = directory()
        val destination = dir.resolve(safe)
        require(!destination.exists()) { "Já existe uma cópia com esse nome." }
        val data = resolver.openInputStream(uri)?.use(::readText)
            ?: error("Não foi possível abrir o documento.")
        val temporary = File.createTempFile(".import-", ".tmp", dir)
        try {
            temporary.writeBytes(data)
            Files.move(temporary.toPath(), destination.toPath())
        } finally {
            temporary.delete()
        }
        return ImportedFile(safe, data.size.toLong())
    }

    fun preview(name: String): String = checkedFile(name).inputStream().use {
        readText(it).toString(Charsets.UTF_8)
    }

    fun remove(name: String) {
        check(checkedFile(name).delete()) { "Não foi possível remover a cópia." }
    }

    /** Bounded one-directory listing; no recursive traversal or symlink following. */
    fun browse(path: String): List<WorkspaceEntry> {
        require(path.isEmpty() || validWorkspacePath(path))
        val base = root.canonicalFile
        val directory = if (path.isEmpty()) base else base.resolve(path)
        require(directory.isDirectory && directory.canonicalFile == directory.absoluteFile &&
            directory.toPath().startsWith(base.toPath())) { "Pasta inválida." }
        val entries = directory.listFiles() ?: error("Não foi possível listar a pasta.")
        return entries.asSequence()
            .filter { !it.name.startsWith(".") && it.canonicalFile == it.absoluteFile &&
                validWorkspacePath(it.name) && (it.isDirectory || it.isFile) }
            .take(512)
            .map { WorkspaceEntry(if (path.isEmpty()) it.name else "$path/${it.name}", it.isDirectory, if (it.isDirectory) 0 else it.length()) }
            .sortedWith(compareBy<WorkspaceEntry> { !it.directory }.thenBy { it.path.lowercase() })
            .toList()
    }

    /** Null = definitely absent; invalid, inaccessible or non-file targets fail closed. */
    fun readExistingWorkspaceFile(path: String): ByteArray? {
        require(validWorkspacePath(path))
        val base = root.canonicalFile
        val file = base.resolve(path)
        require(file.canonicalFile == file.absoluteFile && file.toPath().startsWith(base.toPath()))
        if (Files.notExists(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return null
        return readWorkspaceFile(path)
    }

    fun readWorkspaceFile(path: String): ByteArray {
        require(validWorkspacePath(path)) { "Caminho inválido." }
        val base = root.canonicalFile
        val file = base.resolve(path)
        require(file.isFile && file.canonicalFile == file.absoluteFile &&
            file.canonicalFile.toPath().startsWith(base.toPath())) { "Arquivo inválido." }
        return file.inputStream().use(::readText)
    }

    private fun checkedFile(name: String): File {
        val file = directory().resolve(checkedName(name))
        require(file.isFile && file.canonicalFile == file.absoluteFile) { "Arquivo inválido." }
        return file
    }
}
