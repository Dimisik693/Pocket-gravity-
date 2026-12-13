package com.pocketgravity.ide.agent

import android.net.Uri
import com.pocketgravity.ide.api.GeminiAgentClient
import com.pocketgravity.ide.api.GeminiFunctionCall
import com.pocketgravity.ide.files.SafFileManager
import com.pocketgravity.ide.model.AppSettings
import com.pocketgravity.ide.model.ChatMessage
import com.pocketgravity.ide.model.MessageRole
import com.pocketgravity.ide.model.PendingApproval
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONArray
import org.json.JSONObject

data class ArenaProposal(
    val agentIndex: Int,
    val roleName: String,
    val summary: String,
    val thoughts: String?,
    val plannedMutations: List<GeminiFunctionCall>
)

class AgentOrchestrator(
    private val fileManager: SafFileManager,
    private val geminiClient: GeminiAgentClient
) {
    private var approvalDeferred: CompletableDeferred<Boolean>? = null

    fun resolvePendingApproval(approved: Boolean) {
        approvalDeferred?.complete(approved)
        approvalDeferred = null
    }

    private fun buildSystemPrompt(jdkVersion: Int): String =
        "Ты — автономный AI IDE агент PocketGravity на Android (аналог Antigravity). " +
        "Целевая версия Java/JDK проекта: JDK $jdkVersion. " +
        "У тебя есть доступ к выбранной пользователем папке через инструменты list_files, read_file, write_file, patch_file, delete_file и search_in_files. " +
        "Правила работы:\n" +
        "1. Сначала изучи структуру проекта (list_files) и прочитай нужные файлы (read_file).\n" +
        "2. Для редактирования существующих файлов используй patch_file; для новых — write_file.\n" +
        "3. Работай до полного выполнения задачи и в конце кратко отчитайся на русском языке."

    suspend fun runTask(
        userPrompt: String,
        folderUri: Uri,
        settings: AppSettings,
        onStatusText: (String) -> Unit,
        onMessage: (ChatMessage) -> Unit,
        onUpdateMessage: (String, (ChatMessage) -> ChatMessage) -> Unit,
        onPendingApproval: (PendingApproval?) -> Unit,
        onFilesChanged: () -> Unit
    ) {
        if (userPrompt.trimStart().startsWith("/agent", ignoreCase = true)) {
            val cleanPrompt = userPrompt.trimStart().removePrefix("/agent").removePrefix("/AGENT").trim()
            if (cleanPrompt.isEmpty()) {
                onMessage(ChatMessage(role = MessageRole.ERROR, text = "Укажите задачу после /agent, например: /agent оптимизируй код и добавь тесты"))
                return
            }
            runArenaMode(
                taskPrompt = cleanPrompt,
                folderUri = folderUri,
                settings = settings,
                onStatusText = onStatusText,
                onMessage = onMessage,
                onUpdateMessage = onUpdateMessage,
                onPendingApproval = onPendingApproval,
                onFilesChanged = onFilesChanged
            )
            return
        }

        val contents = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().put(JSONObject().put("text", userPrompt)))
            })
        }

        for (step in 1..settings.maxSteps) {
            onStatusText("Думает...")
            val streamMsg = ChatMessage(role = MessageRole.ASSISTANT, text = "", isStreaming = true)
            var streamInserted = false

            val turnResult = geminiClient.streamNextStep(
                apiKey = settings.apiKey,
                modelName = settings.modelName,
                contents = contents,
                systemPrompt = buildSystemPrompt(settings.targetJdkVersion),
                includeTools = true,
                includeThoughts = settings.showThoughts,
                onPartialThoughts = { th ->
                    if (!streamInserted) {
                        onMessage(streamMsg.copy(thoughts = th))
                        streamInserted = true
                    } else {
                        onUpdateMessage(streamMsg.id) { it.copy(thoughts = th) }
                    }
                },
                onPartialText = { partial ->
                    onStatusText("Пишет ответ...")
                    if (!streamInserted) {
                        onMessage(streamMsg.copy(text = partial))
                        streamInserted = true
                    } else {
                        onUpdateMessage(streamMsg.id) { it.copy(text = partial) }
                    }
                }
            ).getOrElse { err ->
                onStatusText("")
                onMessage(ChatMessage(role = MessageRole.ERROR, text = err.message ?: "Ошибка API"))
                return
            }

            if (streamInserted) {
                onUpdateMessage(streamMsg.id) {
                    it.copy(
                        text = turnResult.text.orEmpty(),
                        thoughts = turnResult.thoughts,
                        isStreaming = false
                    )
                }
            } else if (!turnResult.text.isNullOrBlank() || !turnResult.thoughts.isNullOrBlank()) {
                onMessage(
                    ChatMessage(
                        role = MessageRole.ASSISTANT,
                        text = turnResult.text.orEmpty(),
                        thoughts = turnResult.thoughts
                    )
                )
            }

            contents.put(turnResult.rawModelContent)

            if (turnResult.functionCalls.isEmpty()) {
                onStatusText("")
                return
            }

            val responseParts = JSONArray()
            for (call in turnResult.functionCalls) {
                onStatusText("Выполняет ${call.name}...")
                onMessage(
                    ChatMessage(
                        role = MessageRole.TOOL_CALL,
                        toolName = call.name,
                        text = formatArgs(call)
                    )
                )

                val toolOutput = executeToolWithPolicy(
                    call = call,
                    folderUri = folderUri,
                    autoApprove = settings.autoApproveWrites,
                    onMessage = onMessage,
                    onUpdateMessage = onUpdateMessage,
                    onPendingApproval = onPendingApproval,
                    onFilesChanged = onFilesChanged
                )

                responseParts.put(JSONObject().apply {
                    put("functionResponse", JSONObject().apply {
                        put("name", call.name)
                        put("response", JSONObject().put("result", toolOutput))
                    })
                })
            }

            contents.put(JSONObject().apply {
                put("role", "user")
                put("parts", responseParts)
            })
        }

        onStatusText("")
        onMessage(
            ChatMessage(
                role = MessageRole.ERROR,
                text = "Достигнут лимит шагов агента (${settings.maxSteps})."
            )
        )
    }

    private suspend fun runArenaMode(
        taskPrompt: String,
        folderUri: Uri,
        settings: AppSettings,
        onStatusText: (String) -> Unit,
        onMessage: (ChatMessage) -> Unit,
        onUpdateMessage: (String, (ChatMessage) -> ChatMessage) -> Unit,
        onPendingApproval: (PendingApproval?) -> Unit,
        onFilesChanged: () -> Unit
    ) {
        onStatusText("Арена: планирование команды агентов...")
        val fileTree = fileManager.listFiles(folderUri, "", recursive = true, maxDepth = 3)
            .getOrDefault(emptyList())
            .joinToString("\n") { if (it.isDirectory) "[DIR] ${it.relativePath}" else it.relativePath }

        val planPrompt =
            "Оцени сложность задачи и выбери оптимальное число конкурирующих агентов от 2 до 15. " +
            "Верни СТРОГО JSON вида: {\"count\": 3, \"roles\": [\"Архитектор\", \"Оптимизатор\", \"Тестировщик\"]}.\n" +
            "Задача: $taskPrompt\nФайлы проекта:\n${fileTree.take(3000)}"

        val planContents = JSONArray().put(JSONObject().apply {
            put("role", "user")
            put("parts", JSONArray().put(JSONObject().put("text", planPrompt)))
        })

        val planRes = geminiClient.streamNextStep(
            apiKey = settings.apiKey,
            modelName = settings.modelName,
            contents = planContents,
            systemPrompt = "Ты оркестратор арены ИИ-агентов. Отвечай только валидным JSON.",
            includeTools = false,
            includeThoughts = false
        ).getOrElse {
            onStatusText("")
            onMessage(ChatMessage(role = MessageRole.ERROR, text = "Ошибка планирования арены: ${it.message}"))
            return
        }

        val (agentCount, roles) = parseArenaPlan(planRes.text.orEmpty())
        onMessage(
            ChatMessage(
                role = MessageRole.ARENA_SUMMARY,
                text = "Запущена Арена из $agentCount агентов: ${roles.joinToString(", ")}"
            )
        )

        val proposals = mutableListOf<ArenaProposal>()
        var bestSoFarText = ""

        for (idx in 0 until agentCount) {
            val roleName = roles.getOrElse(idx) { "Агент #${idx + 1}" }
            onStatusText("Арена: Агент ${idx + 1}/$agentCount ($roleName) думает...")

            val agentResult = runSingleArenaContestant(
                agentIndex = idx + 1,
                roleName = roleName,
                taskPrompt = taskPrompt,
                previousProposal = bestSoFarText,
                folderUri = folderUri,
                settings = settings
            )

            proposals.add(agentResult)
            if (agentResult.plannedMutations.isNotEmpty() || agentResult.summary.length > bestSoFarText.length / 2) {
                bestSoFarText = "Предложение от $roleName:\n${agentResult.summary.take(1500)}"
            }

            onMessage(
                ChatMessage(
                    role = MessageRole.ASSISTANT,
                    text = "[Агент ${idx + 1}/$agentCount • $roleName]\n${agentResult.summary}\nИзменений файлов предложено: ${agentResult.plannedMutations.size}",
                    thoughts = agentResult.thoughts
                )
            )
        }

        onStatusText("Арена: Судья выбирает победителя...")
        val winnerIdx = judgeArenaProposals(taskPrompt, proposals, settings)
        val winner = proposals[winnerIdx]

        onMessage(
            ChatMessage(
                role = MessageRole.ARENA_SUMMARY,
                text = "Победитель Арены: Агент #${winner.agentIndex} (${winner.roleName}). Применяю его изменения к файлам (${winner.plannedMutations.size})..."
            )
        )

        for (call in winner.plannedMutations) {
            executeToolWithPolicy(
                call = call,
                folderUri = folderUri,
                autoApprove = settings.autoApproveWrites,
                onMessage = onMessage,
                onUpdateMessage = onUpdateMessage,
                onPendingApproval = onPendingApproval,
                onFilesChanged = onFilesChanged
            )
        }

        onStatusText("")
    }

    private suspend fun runSingleArenaContestant(
        agentIndex: Int,
        roleName: String,
        taskPrompt: String,
        previousProposal: String,
        folderUri: Uri,
        settings: AppSettings
    ): ArenaProposal {
        val sys = buildSystemPrompt(settings.targetJdkVersion) +
            "\nТы участвуешь в Арене агентов в роли '$roleName' (#$agentIndex). " +
            "Изучи нужные файлы (read_file/list_files), а затем предложи максимально качественное решение и вызови write_file / patch_file / delete_file. " +
            "Твои изменения будут оценены судьёй перед применением."

        val userMsg = if (previousProposal.isBlank()) {
            "Задача: $taskPrompt"
        } else {
            "Задача: $taskPrompt\n\nИдея предыдущего участника (улучши её или предложи более сильный вариант):\n$previousProposal"
        }

        val contents = JSONArray().put(JSONObject().apply {
            put("role", "user")
            put("parts", JSONArray().put(JSONObject().put("text", userMsg)))
        })

        val mutations = mutableListOf<GeminiFunctionCall>()
        val summaries = mutableListOf<String>()
        val allThoughts = StringBuilder()

        for (step in 1..6) {
            val res = geminiClient.streamNextStep(
                apiKey = settings.apiKey,
                modelName = settings.modelName,
                contents = contents,
                systemPrompt = sys,
                includeTools = true,
                includeThoughts = settings.showThoughts
            ).getOrNull() ?: break

            if (!res.thoughts.isNullOrBlank()) allThoughts.appendLine(res.thoughts)
            if (!res.text.isNullOrBlank()) summaries.add(res.text)
            contents.put(res.rawModelContent)

            if (res.functionCalls.isEmpty()) break

            val responseParts = JSONArray()
            for (call in res.functionCalls) {
                val output = when (call.name) {
                    "list_files" -> fileManager.listFiles(
                        folderUri,
                        call.args.optString("path", ""),
                        call.args.optBoolean("recursive", false)
                    ).fold(
                        onSuccess = { l -> l.joinToString("\n") { it.relativePath } },
                        onFailure = { "Ошибка: ${it.message}" }
                    )
                    "read_file" -> fileManager.readFile(folderUri, call.args.optString("path", ""))
                        .getOrElse { "Ошибка: ${it.message}" }
                    "search_in_files" -> fileManager.searchInFiles(folderUri, call.args.optString("query", ""))
                        .getOrElse { "Ошибка: ${it.message}" }
                    "write_file", "patch_file", "delete_file" -> {
                        mutations.add(call)
                        "Изменение записано в черновик предложения для судьи Арены."
                    }
                    else -> "Неизвестный инструмент"
                }
                responseParts.put(JSONObject().apply {
                    put("functionResponse", JSONObject().apply {
                        put("name", call.name)
                        put("response", JSONObject().put("result", output))
                    })
                })
            }
            contents.put(JSONObject().apply {
                put("role", "user")
                put("parts", responseParts)
            })
        }

        return ArenaProposal(
            agentIndex = agentIndex,
            roleName = roleName,
            summary = summaries.lastOrNull() ?: "Предложено изменений: ${mutations.size}",
            thoughts = allThoughts.toString().takeIf { it.isNotBlank() },
            plannedMutations = mutations
        )
    }

    private suspend fun judgeArenaProposals(
        taskPrompt: String,
        proposals: List<ArenaProposal>,
        settings: AppSettings
    ): Int {
        val sb = StringBuilder("Задача: $taskPrompt\n\nПредложения участников:\n")
        proposals.forEachIndexed { idx, p ->
            sb.append("[$idx] ${p.roleName} (изменений: ${p.plannedMutations.size}): ${p.summary.take(500)}\n")
        }
        sb.append("\nВерни ТОЛЬКО индекс (число от 0 до ${proposals.lastIndex}) лучшего решения.")

        val contents = JSONArray().put(JSONObject().apply {
            put("role", "user")
            put("parts", JSONArray().put(JSONObject().put("text", sb.toString())))
        })

        val res = geminiClient.streamNextStep(
            apiKey = settings.apiKey,
            modelName = settings.modelName,
            contents = contents,
            systemPrompt = "Ты строгий судья кода. Верни только одно целое число — индекс победителя.",
            includeTools = false,
            includeThoughts = false
        ).getOrNull()

        val parsed = Regex("\\d+").find(res?.text.orEmpty())?.value?.toIntOrNull()
        if (parsed != null && parsed in proposals.indices) return parsed
        return proposals.indices.maxByOrNull { proposals[it].plannedMutations.size } ?: 0
    }

    private fun parseArenaPlan(raw: String): Pair<Int, List<String>> {
        return runCatching {
            val jsonStr = raw.substringAfter("{").substringBeforeLast("}")
            val obj = JSONObject("{$jsonStr}")
            val count = obj.optInt("count", 3).coerceIn(2, 15)
            val arr = obj.optJSONArray("roles") ?: JSONArray()
            val roles = mutableListOf<String>()
            for (i in 0 until count) {
                roles.add(arr.optString(i).ifBlank { "Агент #${i + 1}" })
            }
            count to roles
        }.getOrElse {
            3 to listOf("Архитектор", "Инженер реализации", "Ревьюер")
        }
    }

    private suspend fun executeToolWithPolicy(
        call: GeminiFunctionCall,
        folderUri: Uri,
        autoApprove: Boolean,
        onMessage: (ChatMessage) -> Unit,
        onUpdateMessage: (String, (ChatMessage) -> ChatMessage) -> Unit,
        onPendingApproval: (PendingApproval?) -> Unit,
        onFilesChanged: () -> Unit
    ): String {
        val args = call.args
        return when (call.name) {
            "list_files" -> {
                val path = args.optString("path", "")
                val recursive = args.optBoolean("recursive", false)
                fileManager.listFiles(folderUri, path, recursive).fold(
                    onSuccess = { list ->
                        if (list.isEmpty()) "Папка пуста."
                        else list.joinToString("\n") { item ->
                            if (item.isDirectory) "[DIR] ${item.relativePath}/"
                            else "[FILE] ${item.relativePath} (${item.sizeBytes} B)"
                        }
                    },
                    onFailure = { "Ошибка: ${it.message}" }
                )
            }

            "read_file" -> {
                val path = args.optString("path", "")
                fileManager.readFile(folderUri, path).fold(
                    onSuccess = { it },
                    onFailure = { "Ошибка: ${it.message}" }
                )
            }

            "search_in_files" -> {
                val query = args.optString("query", "")
                fileManager.searchInFiles(folderUri, query).fold(
                    onSuccess = { it },
                    onFailure = { "Ошибка: ${it.message}" }
                )
            }

            "write_file" -> {
                val path = args.optString("path", "")
                val newContent = args.optString("content", "")
                val oldContent = fileManager.readFile(folderUri, path, 200_000).getOrDefault("")
                val diff = fileManager.computeDiffResult(oldContent, newContent)

                val approved = requestApprovalIfNeeded(
                    autoApprove = autoApprove,
                    actionTitle = "Запись: $path",
                    filePath = path,
                    diffText = diff.preview,
                    addedLines = diff.addedLines,
                    removedLines = diff.removedLines,
                    onMessage = onMessage,
                    onUpdateMessage = onUpdateMessage,
                    onPendingApproval = onPendingApproval
                )

                if (!approved) return "Пользователь отклонил запись файла $path."
                fileManager.writeFile(folderUri, path, newContent).fold(
                    onSuccess = {
                        onFilesChanged()
                        onMessage(
                            ChatMessage(
                                role = MessageRole.FILE_CHANGE,
                                text = "Изменён файл",
                                filePath = path,
                                addedLines = diff.addedLines,
                                removedLines = diff.removedLines
                            )
                        )
                        it
                    },
                    onFailure = { "Ошибка: ${it.message}" }
                )
            }

            "patch_file" -> {
                val path = args.optString("path", "")
                val target = args.optString("target_text", "")
                val replacement = args.optString("replacement_text", "")
                val diff = fileManager.computeDiffResult(target, replacement)

                val approved = requestApprovalIfNeeded(
                    autoApprove = autoApprove,
                    actionTitle = "Патч: $path",
                    filePath = path,
                    diffText = diff.preview,
                    addedLines = diff.addedLines,
                    removedLines = diff.removedLines,
                    onMessage = onMessage,
                    onUpdateMessage = onUpdateMessage,
                    onPendingApproval = onPendingApproval
                )

                if (!approved) return "Пользователь отклонил патч файла $path."
                fileManager.patchFile(folderUri, path, target, replacement).fold(
                    onSuccess = {
                        onFilesChanged()
                        onMessage(
                            ChatMessage(
                                role = MessageRole.FILE_CHANGE,
                                text = "Обновлён файл",
                                filePath = path,
                                addedLines = diff.addedLines,
                                removedLines = diff.removedLines
                            )
                        )
                        it
                    },
                    onFailure = { "Ошибка: ${it.message}" }
                )
            }

            "delete_file" -> {
                val path = args.optString("path", "")
                val oldContent = fileManager.readFile(folderUri, path, 200_000).getOrDefault("")
                val removedCount = if (oldContent.isEmpty()) 1 else oldContent.lines().size

                val approved = requestApprovalIfNeeded(
                    autoApprove = autoApprove,
                    actionTitle = "Удаление: $path",
                    filePath = path,
                    diffText = "- Удалить $path",
                    addedLines = 0,
                    removedLines = removedCount,
                    onMessage = onMessage,
                    onUpdateMessage = onUpdateMessage,
                    onPendingApproval = onPendingApproval
                )

                if (!approved) return "Пользователь отклонил удаление $path."
                fileManager.deleteFile(folderUri, path).fold(
                    onSuccess = {
                        onFilesChanged()
                        onMessage(
                            ChatMessage(
                                role = MessageRole.FILE_CHANGE,
                                text = "Удалён файл",
                                filePath = path,
                                addedLines = 0,
                                removedLines = removedCount
                            )
                        )
                        it
                    },
                    onFailure = { "Ошибка: ${it.message}" }
                )
            }

            else -> "Неизвестный инструмент: ${call.name}"
        }
    }

    private suspend fun requestApprovalIfNeeded(
        autoApprove: Boolean,
        actionTitle: String,
        filePath: String,
        diffText: String,
        addedLines: Int,
        removedLines: Int,
        onMessage: (ChatMessage) -> Unit,
        onUpdateMessage: (String, (ChatMessage) -> ChatMessage) -> Unit,
        onPendingApproval: (PendingApproval?) -> Unit
    ): Boolean {
        if (autoApprove) return true

        val diffMsg = ChatMessage(
            role = MessageRole.DIFF_APPROVAL,
            text = actionTitle,
            filePath = filePath,
            diffPreview = diffText,
            addedLines = addedLines,
            removedLines = removedLines,
            isResolved = false,
            isApproved = false
        )
        onMessage(diffMsg)

        val deferred = CompletableDeferred<Boolean>()
        approvalDeferred = deferred
        onPendingApproval(PendingApproval(diffMsg.id, actionTitle, filePath, diffText))
        val decision = deferred.await()
        onPendingApproval(null)
        onUpdateMessage(diffMsg.id) { it.copy(isResolved = true, isApproved = decision) }
        return decision
    }

    private fun formatArgs(call: GeminiFunctionCall): String {
        val keys = call.args.keys().asSequence().toList()
        return keys.joinToString(", ") { key ->
            val v = call.args.opt(key)?.toString().orEmpty()
            val shortV = if (v.length > 60) v.take(60) + "..." else v
            "$key=$shortV"
        }
    }
}
