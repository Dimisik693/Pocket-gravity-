package com.pocketgravity.ide.files

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import com.pocketgravity.ide.model.AttachmentKind
import com.pocketgravity.ide.model.ChatAttachment
import com.pocketgravity.ide.model.DiffResult
import com.pocketgravity.ide.model.ExtraFolder
import com.pocketgravity.ide.model.FileItem
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import okhttp3.OkHttpClient
import okhttp3.Request

class SafFileManager(private val context: Context) {

    fun getRootName(treeUri: Uri): String {
        val root = DocumentFile.fromTreeUri(context, treeUri)
        return root?.name ?: "Выбранная папка"
    }

    fun resolveFolderUri(
        mainUri: Uri,
        extraFolders: List<ExtraFolder>,
        rawPath: String
    ): Pair<Uri, String> {
        val trimmed = rawPath.trim()
        if (trimmed.startsWith("@")) {
            val slashIdx = trimmed.indexOf('/')
            val alias = if (slashIdx > 0) trimmed.substring(1, slashIdx) else trimmed.substring(1)
            val rest = if (slashIdx > 0) trimmed.substring(slashIdx + 1) else ""
            val match = extraFolders.firstOrNull {
                it.alias.equals(alias, ignoreCase = true) || it.name.equals(alias, ignoreCase = true)
            }
            if (match != null) return match.uri to rest
        }
        return mainUri to trimmed
    }

    fun readAttachmentFromUri(uri: Uri, forcedKind: AttachmentKind? = null): Result<ChatAttachment> = runCatching {
        val resolver = context.contentResolver
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        var name = "attachment"
        var size = 0L
        resolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                if (sizeIdx >= 0) size = cursor.getLong(sizeIdx)
            }
        }

        val kind = forcedKind ?: when {
            mime.startsWith("image/") -> AttachmentKind.IMAGE
            mime.startsWith("video/") -> AttachmentKind.VIDEO
            else -> AttachmentKind.FILE
        }

        val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
            ?: error("Не удалось прочитать файл")

        if (kind == AttachmentKind.IMAGE || kind == AttachmentKind.VIDEO) {
            if (bytes.size > 12 * 1024 * 1024) {
                error("Медиафайл больше 12 МБ — сожмите его перед отправкой по API.")
            }
            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            ChatAttachment(
                name = name,
                mimeType = mime,
                kind = kind,
                base64Data = b64,
                sizeBytes = bytes.size.toLong()
            )
        } else {
            val text = bytes.toString(Charsets.UTF_8).take(40_000)
            ChatAttachment(
                name = name,
                mimeType = mime,
                kind = AttachmentKind.FILE,
                textContent = text,
                sizeBytes = bytes.size.toLong()
            )
        }
    }

    fun listFiles(
        treeUri: Uri,
        relativePath: String = "",
        recursive: Boolean = false,
        maxDepth: Int = 3
    ): Result<List<FileItem>> = runCatching {
        val root = DocumentFile.fromTreeUri(context, treeUri)
            ?: error("Нет доступа к корневой папке")
        val targetDir = if (relativePath.isBlank() || relativePath == ".") {
            root
        } else {
            resolveDocument(root, relativePath)
                ?: error("Папка не найдена: $relativePath")
        }
        if (!targetDir.isDirectory) {
            error("Указанный путь не является папкой: $relativePath")
        }

        val items = mutableListOf<FileItem>()
        collectFiles(targetDir, relativePath.trim('/'), recursive, 0, maxDepth, items)
        items.sortedWith(compareBy<FileItem> { !it.isDirectory }.thenBy { it.relativePath.lowercase() })
    }

    private fun collectFiles(
        dir: DocumentFile,
        prefix: String,
        recursive: Boolean,
        depth: Int,
        maxDepth: Int,
        out: MutableList<FileItem>
    ) {
        for (child in dir.listFiles()) {
            val name = child.name ?: continue
            if (name.startsWith(".git") || name == "build" || name == "node_modules") continue
            val rel = if (prefix.isEmpty()) name else "$prefix/$name"
            out.add(
                FileItem(
                    name = name,
                    relativePath = rel,
                    isDirectory = child.isDirectory,
                    sizeBytes = if (child.isDirectory) 0L else child.length()
                )
            )
            if (recursive && child.isDirectory && depth < maxDepth) {
                collectFiles(child, rel, true, depth + 1, maxDepth, out)
            }
        }
    }

    fun readFile(treeUri: Uri, relativePath: String, maxChars: Int = 40_000): Result<String> = runCatching {
        val root = DocumentFile.fromTreeUri(context, treeUri)
            ?: error("Нет доступа к папке")
        val doc = resolveDocument(root, relativePath)
            ?: error("Файл не найден: $relativePath")
        if (doc.isDirectory) error("Это папка, а не файл: $relativePath")

        val input = context.contentResolver.openInputStream(doc.uri)
            ?: error("Не удалось открыть поток чтения: $relativePath")
        val text = input.use { stream ->
            BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).readText()
        }
        if (text.length > maxChars) {
            text.take(maxChars) + "\n... [обрезано, всего символов: ${text.length}]"
        } else {
            text
        }
    }

    fun writeFile(treeUri: Uri, relativePath: String, content: String): Result<String> = runCatching {
        val root = DocumentFile.fromTreeUri(context, treeUri)
            ?: error("Нет доступа к папке")
        val cleanPath = relativePath.trim().trimStart('/')
        require(cleanPath.isNotEmpty() && !cleanPath.contains("..")) {
            "Некорректный путь: $relativePath"
        }

        val parts = cleanPath.split("/").filter { it.isNotEmpty() }
        var currentDir = root
        for (i in 0 until parts.size - 1) {
            val dirName = parts[i]
            val existing = currentDir.findFile(dirName)
            currentDir = when {
                existing != null && existing.isDirectory -> existing
                existing == null -> currentDir.createDirectory(dirName)
                    ?: error("Не удалось создать папку: $dirName")
                else -> error("Путь конфликтует с файлом: $dirName")
            }
        }

        val fileName = parts.last()
        var targetFile = currentDir.findFile(fileName)
        if (targetFile == null) {
            val mime = guessMimeType(fileName)
            targetFile = currentDir.createFile(mime, fileName)
                ?: error("Не удалось создать файл: $fileName")
        }

        context.contentResolver.openOutputStream(targetFile.uri, "wt")?.use { out ->
            out.write(content.toByteArray(Charsets.UTF_8))
            out.flush()
        } ?: error("Не удалось открыть файл для записи: $relativePath")

        "Файл сохранён: $cleanPath (${content.length} симв.)"
    }

    fun writeBinaryFile(treeUri: Uri, relativePath: String, bytes: ByteArray): Result<String> = runCatching {
        val root = DocumentFile.fromTreeUri(context, treeUri)
            ?: error("Нет доступа к папке")
        val cleanPath = relativePath.trim().trimStart('/')
        val parts = cleanPath.split("/").filter { it.isNotEmpty() }
        var currentDir = root
        for (i in 0 until parts.size - 1) {
            val dirName = parts[i]
            val existing = currentDir.findFile(dirName)
            currentDir = existing?.takeIf { it.isDirectory }
                ?: currentDir.createDirectory(dirName)
                ?: error("Не удалось создать папку: $dirName")
        }
        val fileName = parts.last()
        var targetFile = currentDir.findFile(fileName)
        if (targetFile == null) {
            targetFile = currentDir.createFile("application/gzip", fileName)
                ?: error("Не удалось создать файл: $fileName")
        }
        context.contentResolver.openOutputStream(targetFile.uri, "wt")?.use { out ->
            out.write(bytes)
            out.flush()
        } ?: error("Не удалось записать файл: $relativePath")
        cleanPath
    }

    fun patchFile(
        treeUri: Uri,
        relativePath: String,
        targetText: String,
        replacementText: String
    ): Result<String> = runCatching {
        val current = readFile(treeUri, relativePath, maxChars = 200_000).getOrThrow()
        if (!current.contains(targetText)) {
            error("Фрагмент target_text не найден в файле $relativePath")
        }
        val updated = current.replaceFirst(targetText, replacementText)
        writeFile(treeUri, relativePath, updated).getOrThrow()
        "Патч применён к $relativePath"
    }

    fun deleteFile(treeUri: Uri, relativePath: String): Result<String> = runCatching {
        val root = DocumentFile.fromTreeUri(context, treeUri)
            ?: error("Нет доступа к папке")
        val doc = resolveDocument(root, relativePath)
            ?: error("Файл или папка не найдены: $relativePath")
        if (!doc.delete()) {
            error("Не удалось удалить: $relativePath")
        }
        "Удалено: $relativePath"
    }

    fun searchInFiles(treeUri: Uri, query: String, maxMatches: Int = 30): Result<String> = runCatching {
        require(query.isNotBlank()) { "Пустой поисковый запрос" }
        val allFiles = listFiles(treeUri, "", recursive = true, maxDepth = 4).getOrThrow()
            .filter { !it.isDirectory && it.sizeBytes < 300_000 }

        val matches = mutableListOf<String>()
        for (file in allFiles) {
            if (matches.size >= maxMatches) break
            val content = readFile(treeUri, file.relativePath, maxChars = 100_000).getOrNull() ?: continue
            val lines = content.lines()
            lines.forEachIndexed { idx, line ->
                if (matches.size < maxMatches && line.contains(query, ignoreCase = true)) {
                    matches.add("${file.relativePath}:${idx + 1}: ${line.trim().take(120)}")
                }
            }
        }
        if (matches.isEmpty()) "Совпадений для '$query' не найдено."
        else matches.joinToString("\n")
    }

    fun computeDiffResult(oldText: String, newText: String, maxLines: Int = 40): DiffResult {
        val oldLines = if (oldText.isEmpty()) emptyList() else oldText.lines()
        val newLines = if (newText.isEmpty()) emptyList() else newText.lines()

        val m = oldLines.size
        val n = newLines.size
        if (m * n > 250_000) {
            val removed = oldLines.size
            val added = newLines.size
            val preview = newLines.take(maxLines).joinToString("\n") { "+ $it" }
            return DiffResult(added, removed, preview)
        }

        val dp = Array(m + 1) { IntArray(n + 1) }
        for (i in m - 1 downTo 0) {
            for (j in n - 1 downTo 0) {
                dp[i][j] = if (oldLines[i] == newLines[j]) {
                    dp[i + 1][j + 1] + 1
                } else {
                    maxOf(dp[i + 1][j], dp[i][j + 1])
                }
            }
        }

        var i = 0
        var j = 0
        var added = 0
        var removed = 0
        val out = mutableListOf<String>()

        while (i < m && j < n) {
            when {
                oldLines[i] == newLines[j] -> { i++; j++ }
                dp[i + 1][j] >= dp[i][j + 1] -> {
                    removed++
                    if (out.size < maxLines) out.add("- ${oldLines[i]}")
                    i++
                }
                else -> {
                    added++
                    if (out.size < maxLines) out.add("+ ${newLines[j]}")
                    j++
                }
            }
        }
        while (i < m) {
            removed++
            if (out.size < maxLines) out.add("- ${oldLines[i]}")
            i++
        }
        while (j < n) {
            added++
            if (out.size < maxLines) out.add("+ ${newLines[j]}")
            j++
        }

        val preview = if (out.isEmpty()) "(без изменений)" else out.joinToString("\n")
        return DiffResult(addedLines = added, removedLines = removed, preview = preview)
    }

    fun exportFolderToCache(treeUri: Uri, targetDir: java.io.File): Result<Int> = runCatching {
        if (targetDir.exists()) targetDir.deleteRecursively()
        targetDir.mkdirs()
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: error("Нет доступа к папке")
        var count = 0
        fun copyDir(dir: DocumentFile, outDir: java.io.File, depth: Int) {
            if (depth > 4 || count > 80) return
            for (child in dir.listFiles()) {
                val name = child.name ?: continue
                if (name.startsWith(".") || name == "build" || name == "node_modules") continue
                if (child.isDirectory) {
                    val sub = java.io.File(outDir, name)
                    sub.mkdirs()
                    copyDir(child, sub, depth + 1)
                } else if (child.length() < 5 * 1024 * 1024) {
                    val outFile = java.io.File(outDir, name)
                    context.contentResolver.openInputStream(child.uri)?.use { inp ->
                        outFile.outputStream().use { out -> inp.copyTo(out) }
                    }
                    count++
                }
            }
        }
        copyDir(root, targetDir, 0)
        count
    }

    private fun resolveDocument(root: DocumentFile, relativePath: String): DocumentFile? {
        val parts = relativePath.trim().trim('/').split("/").filter { it.isNotEmpty() }
        var current: DocumentFile? = root
        for (part in parts) {
            if (part == "..") return null
            current = current?.findFile(part)
            if (current == null) return null
        }
        return current
    }

    private fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        if (ext in setOf("kt", "java", "py", "js", "ts", "tsx", "jsx", "md", "txt", "json", "xml", "yml", "yaml", "html", "css", "sh", "gradle", "kts")) {
            return "text/plain"
        }
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    fun importGitHubRepoZip(
        treeUri: Uri,
        repoUrl: String,
        onProgress: (String) -> Unit
    ): Result<Int> = runCatching {
        val root = DocumentFile.fromTreeUri(context, treeUri)
            ?: error("Нет доступа к рабочей папке")

        val cleanUrl = repoUrl.trim().removeSuffix("/").removeSuffix(".git")
        val pathPart = when {
            cleanUrl.startsWith("https://github.com/") -> cleanUrl.removePrefix("https://github.com/")
            cleanUrl.startsWith("http://github.com/") -> cleanUrl.removePrefix("http://github.com/")
            else -> cleanUrl
        }
        val segs = pathPart.split("/").filter { it.isNotBlank() }
        require(segs.size >= 2) { "Укажите ссылку вида https://github.com/user/repo" }
        val owner = segs[0]
        val repo = segs[1]

        val http = OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()

        val candidates = listOf(
            "https://github.com/$owner/$repo/archive/refs/heads/main.zip",
            "https://github.com/$owner/$repo/archive/refs/heads/master.zip"
        )

        var resp: okhttp3.Response? = null
        for (url in candidates) {
            onProgress("Скачивание $owner/$repo...")
            val r = http.newCall(Request.Builder().url(url).get().build()).execute()
            if (r.isSuccessful) {
                resp = r
                break
            }
            r.close()
        }
        val activeResp = resp ?: error("Не удалось скачать репозиторий (проверьте ссылку и ветку main/master).")

        val dirCache = hashMapOf("" to root)
        fun getOrCreateDir(dirPath: String): DocumentFile {
            dirCache[dirPath]?.let { return it }
            val parts = dirPath.split("/").filter { it.isNotEmpty() }
            var curr = root
            var acc = ""
            for (part in parts) {
                acc = if (acc.isEmpty()) part else "$acc/$part"
                val cached = dirCache[acc]
                if (cached != null) {
                    curr = cached
                } else {
                    val found = curr.findFile(part)?.takeIf { it.isDirectory }
                        ?: curr.createDirectory(part)
                        ?: error("Не удалось создать папку $part")
                    dirCache[acc] = found
                    curr = found
                }
            }
            return curr
        }

        var importedCount = 0
        activeResp.use { r ->
            val stream = r.body?.byteStream() ?: error("Пустой ZIP-ответ")
            ZipInputStream(stream).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val rawName = entry.name
                        val slashIdx = rawName.indexOf('/')
                        val relPath = if (slashIdx >= 0) rawName.substring(slashIdx + 1) else rawName
                        if (relPath.isNotBlank() && !relPath.startsWith(".git/") && entry.size <= 512_000L) {
                            val bytes = zis.readBytes()
                            if (bytes.size <= 512_000) {
                                val parentPath = relPath.substringBeforeLast('/', "")
                                val fileName = relPath.substringAfterLast('/')
                                val targetDir = getOrCreateDir(parentPath)
                                val existing = targetDir.findFile(fileName)
                                val targetFile = existing ?: targetDir.createFile(guessMimeType(fileName), fileName)
                                if (targetFile != null) {
                                    context.contentResolver.openOutputStream(targetFile.uri, "wt")?.use { out ->
                                        out.write(bytes)
                                        out.flush()
                                    }
                                    importedCount++
                                    if (importedCount % 10 == 0) {
                                        onProgress("Распаковано файлов: $importedCount...")
                                    }
                                }
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        }
        importedCount
    }
}
