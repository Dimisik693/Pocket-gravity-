package com.pocketgravity.ide.agent

import android.net.Uri
import com.pocketgravity.ide.api.AgentToolCall
import com.pocketgravity.ide.api.UniversalLlmClient
import com.pocketgravity.ide.files.SafFileManager
import com.pocketgravity.ide.model.ApiProfile
import com.pocketgravity.ide.model.AppSettings
import com.pocketgravity.ide.model.ChatAttachment
import com.pocketgravity.ide.model.ChatMessage
import com.pocketgravity.ide.model.ExtraFolder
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
    val plannedMutations: List<AgentToolCall>
)

class AgentOrchestrator(
    private val fileManager: SafFileManager,
    private val llmClient: UniversalLlmClient
) {
    private var approvalDeferred: CompletableDeferred<Boolean>? = null

    fun resolvePendingApproval(approved: Boolean) {
        approvalDeferred?.complete(approved)
        approvalDeferred = null
    }

    private fun buildSystemPrompt(
        jdkVersion: Int,
        extraFolders: List<ExtraFolder>,
        recentMemory: String
    ): String {
        val foldersNote = if (extraFolders.isEmpty()) "" else {
            "\nДополнительные папки (обращайтесь через @алиас/путь): " +
                extraFolders.joinToString(", ") { "@${it.alias} (${it.name})" }
        }
        return "Ты — автономный AI IDE агент PocketGravity на Android (аналог Antigravity). " +
            "Целевая версия Java/JDK проекта: JDK $jdkVersion.$foldersNote$recentMemory\n" +
            "Инструменты: list_files, read_file, write_file, patch_file, delete_file, search_in_files.\n" +
            "Правила: сначала изучи файлы, затем делай изменения; для правки используй patch_file, для новых файлов — write_file; отчитайся на русском языке."
    }

    private fun buildConversationHistory(
        settings: AppSettings,
        priorMessages: List<ChatMessage>,
        currentUserPrompt: String,
        attachments: List<ChatAttachment>
    ): JSONArray {
        val arr = JSONArray()
        // Include full memory of current chat
        val relevant = priorMessages.filter {
            it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT || it.role == MessageRole.FILE_CHANGE
        }
        relevant.forEach { msg ->
            when (msg.role) {
                MessageRole.USER -> arr.put(llmClient.buildUserMessage(settings.provider, msg.text))
                MessageRole.ASSISTANT -> {
                    if (msg.text.isNotBlank()) {
                        val role = if (settings.provider == com.pocketgravity.ide.model.LlmProvider.GEMINI) "model" else "assistant"
                        if (settings.provider == com.pocketgravity.ide.model.LlmProvider.GEMINI) {
                            arr.put(JSONObject().put("role", role).put("parts", JSONArray().put(JSONObject().put("text", msg.text))))
                        } else {
                            arr.put(JSONObject().put("role", role).put("content", msg.text))
                        }
                    }
                }
                MessageRole.FILE_CHANGE -> {
                    val note = "[Система: изменён файл ${msg.filePath} (+${msg.addedLines} -${msg.removedLines})]"
                    arr.put(llmClient.buildUserMessage(settings.provider, note))
                }
                else -> {}
            }
        }
        arr.put(llmClient.buildUserMessage(settings.provider, currentUserPrompt, attachments))
        return arr
    }

    suspend fun runTask(
        userPrompt: String,
        attachments: List<ChatAttachment>,
        priorMessages: List<ChatMessage>,
        recentChatsMemory: String,
        folderUri: Uri,
        extraFolders: List<ExtraFolder>,
        settings: AppSettings,
        fallbackProfiles: List<ApiProfile> = emptyList(),
        autoFallback429: Boolean = true,
        onStatusText: (String) -> Unit,
        onMessage: (ChatMessage) -> Unit,
        onUpdateMessage: (String, (ChatMessage) -> ChatMessage) -> Unit,
        onPendingApproval: (PendingApproval?) -> Unit,
        onFilesChanged: () -> Unit
    ) {
        if (userPrompt.trimStart().startsWith("/agent", ignoreCase = true)) {
            val cleanPrompt = userPrompt.trimStart().removePrefix("/agent").removePrefix("/AGENT").trim()
            if (cleanPrompt.isEmpty()) {
                onMessage(ChatMessage(role = MessageRole.ERROR, text = "Укажите задачу после /agent"))
                return
            }
            runArenaMode(
                taskPrompt = cleanPrompt,
                attachments = attachments,
                recentChatsMemory = recentChatsMemory,
                folderUri = folderUri,
                extraFolders = extraFolders,
                settings = settings,
                onStatusText = onStatusText,
                onMessage = onMessage,
                onUpdateMessage = onUpdateMessage,
                onPendingApproval = onPendingApproval,
                onFilesChanged = onFilesChanged
            )
            return
        }

        val resolvedPrompt = resolveAtFileMentions(userPrompt, folderUri, extraFolders)
        var activeSettings = settings
        val conversation = buildConversationHistory(activeSettings, priorMessages, resolvedPrompt, attachments)
        val sysPrompt = buildSystemPrompt(activeSettings.targetJdkVersion, extraFolders, recentChatsMemory)

        for (step in 1..activeSettings.maxSteps) {
            onStatusText("Думает...")
            val streamMsg = ChatMessage(role = MessageRole.ASSISTANT, text = "", isStreaming = true)
            var streamInserted = false

            var attemptResult = llmClient.streamNextStepWithRetry(
                provider = activeSettings.provider,
                apiKey = activeSettings.apiKey,
                customBaseUrl = activeSettings.customBaseUrl,
                modelName = activeSettings.modelName,
                conversation = conversation,
                systemPrompt = sysPrompt,
                includeTools = true,
                includeThoughts = activeSettings.showThoughts,
                onStatusText = onStatusText,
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
            )

            if (attemptResult.isFailure && autoFallback429) {
                val errMsg = attemptResult.exceptionOrNull()?.message.orEmpty()
                if (errMsg.contains("429") || errMsg.contains("Лимит")) {
                    val candidates = fallbackProfiles.filter {
                        it.apiKey != activeSettings.apiKey || it.provider != activeSettings.provider || it.customBaseUrl != activeSettings.customBaseUrl
                    }
                    for (alt in candidates) {
                        onStatusText("Лимит 429 — переключение на профиль ${alt.name}...")
                        val altSettings = activeSettings.copy(
                            apiKey = alt.apiKey,
                            provider = alt.provider,
                            customBaseUrl = alt.customBaseUrl,
                            modelName = alt.modelName
                        )
                        val altRes = llmClient.streamNextStepWithRetry(
                            provider = altSettings.provider,
                            apiKey = altSettings.apiKey,
                            customBaseUrl = altSettings.customBaseUrl,
                            modelName = altSettings.modelName,
                            conversation = conversation,
                            systemPrompt = sysPrompt,
                            includeTools = true,
                            includeThoughts = altSettings.showThoughts,
                            onStatusText = onStatusText,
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
                        )
                        if (altRes.isSuccess) {
                            activeSettings = altSettings
                            attemptResult = altRes
                            onMessage(ChatMessage(role = MessageRole.ASSISTANT, text = "⚡ Авто-переключение на профиль «${alt.name}» (${alt.modelName})."))
                            break
                        }
                    }
                }
            }

            val turnResult = attemptResult.getOrElse { err ->
                onStatusText("")
                onMessage(ChatMessage(role = MessageRole.ERROR, text = err.message ?: "Ошибка API"))
                return
            }

            if (streamInserted) {
                onUpdateMessage(streamMsg.id) {
                    it.copy(text = turnResult.text.orEmpty(), thoughts = turnResult.thoughts, isStreaming = false)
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

            conversation.put(turnResult.rawAssistantMessage)

            if (turnResult.toolCalls.isEmpty()) {
                onStatusText("")
                return
            }

            val toolResults = mutableListOf<Pair<AgentToolCall, String>>()
            for (call in turnResult.toolCalls) {
                onStatusText("Выполняет ${call.name}...")
                onMessage(ChatMessage(role = MessageRole.TOOL_CALL, toolName = call.name, text = formatArgs(call)))

                val output = executeToolWithPolicy(
                    call = call,
                    folderUri = folderUri,
                    extraFolders = extraFolders,
                    autoApprove = settings.autoApproveWrites,
                    onMessage = onMessage,
                    onUpdateMessage = onUpdateMessage,
                    onPendingApproval = onPendingApproval,
                    onFilesChanged = onFilesChanged
                )
                toolResults.add(call to output)
            }

            llmClient.appendToolResults(settings.provider, conversation, toolResults)
        }

        onStatusText("")
        onMessage(ChatMessage(role = MessageRole.ERROR, text = "Достигнут лимит шагов агента (${settings.maxSteps})."))
    }

    private suspend fun runArenaMode(
        taskPrompt: String,
        attachments: List<ChatAttachment>,
        recentChatsMemory: String,
        folderUri: Uri,
        extraFolders: List<ExtraFolder>,
        settings: AppSettings,
        onStatusText: (String) -> Unit,
        onMessage: (ChatMessage) -> Unit,
        onUpdateMessage: (String, (ChatMessage) -> ChatMessage) -> Unit,
        onPendingApproval: (PendingApproval?) -> Unit,
        onFilesChanged: () -> Unit
    ) {
        onStatusText("Арена: анализ проекта и планирование агентов...")
        val fileTree = fileManager.listFiles(folderUri, "", recursive = true, maxDepth = 3)
            .getOrDefault(emptyList())
            .joinToString("\n") { if (it.isDirectory) "[DIR] ${it.relativePath}" else it.relativePath }

        val planPrompt =
            "Оцени сложность задачи и выбери число конкурирующих агентов от 2 до 15. " +
            "Верни СТРОГО JSON: {\"count\": 3, \"roles\": [\"Архитектор\", \"Оптимизатор\", \"Тестировщик\"]}.\n" +
            "Задача: $taskPrompt\nФайлы:\n${fileTree.take(3000)}"

        val planConv = JSONArray().put(llmClient.buildUserMessage(settings.provider, planPrompt, attachments))
        val planRes = llmClient.streamNextStepWithRetry(
            provider = settings.provider,
            apiKey = settings.apiKey,
            customBaseUrl = settings.customBaseUrl,
            modelName = settings.modelName,
            conversation = planConv,
            systemPrompt = "Ты оркестратор Арены ИИ-агентов. Отвечай только валидным JSON.",
            includeTools = false,
            includeThoughts = false,
            onStatusText = onStatusText
        ).getOrElse {
            onStatusText("")
            onMessage(ChatMessage(role = MessageRole.ERROR, text = "Ошибка планирования арены: ${it.message}"))
            return
        }

        val (agentCount, roles) = parseArenaPlan(planRes.text.orEmpty())
        onMessage(ChatMessage(role = MessageRole.ARENA_SUMMARY, text = "Запущена Арена из $agentCount агентов: ${roles.joinToString(", ")}"))

        val proposals = mutableListOf<ArenaProposal>()
        var bestSoFarText = ""

        for (idx in 0 until agentCount) {
            val roleName = roles.getOrElse(idx) { "Агент #${idx + 1}" }
            onStatusText("Арена: Агент ${idx + 1}/$agentCount ($roleName) работает...")

            val agentResult = runSingleArenaContestant(
                agentIndex = idx + 1,
                roleName = roleName,
                taskPrompt = taskPrompt,
                fileTreeSnapshot = fileTree,
                previousProposal = bestSoFarText,
                folderUri = folderUri,
                extraFolders = extraFolders,
                recentMemory = recentChatsMemory,
                settings = settings,
                onStatusText = { subStatus -> onStatusText("Агент ${idx + 1}/$agentCount ($roleName): $subStatus") }
            )

            proposals.add(agentResult)
            if (agentResult.plannedMutations.isNotEmpty()) {
                val diffDesc = agentResult.plannedMutations.joinToString("\n") { "${it.name}: ${it.args.optString("path")}" }
                bestSoFarText = "Предыдущий участник ($roleName) предложил:\n${agentResult.summary.take(1000)}\nФайлы:\n$diffDesc"
            }

            onMessage(
                ChatMessage(
                    role = MessageRole.ASSISTANT,
                    text = "[Агент ${idx + 1}/$agentCount • $roleName]\n${agentResult.summary}\nПредложено изменений файлов: ${agentResult.plannedMutations.size}",
                    thoughts = agentResult.thoughts
                )
            )
        }

        val validProposals = proposals.filter { it.plannedMutations.isNotEmpty() }
        if (validProposals.isEmpty()) {
            onStatusText("")
            onMessage(ChatMessage(role = MessageRole.ERROR, text = "Ни один агент не предложил изменений файлов. Попробуйте уточнить задачу."))
            return
        }

        onStatusText("Арена: Судья оценивает ${validProposals.size} решений...")
        val (winner, reason) = judgeArenaProposals(taskPrompt, validProposals, settings, onStatusText)

        onMessage(
            ChatMessage(
                role = MessageRole.ARENA_SUMMARY,
                text = "Победитель Арены: Агент #${winner.agentIndex} (${winner.roleName}).\nПричина: $reason\nПрименяю изменения (${winner.plannedMutations.size})..."
            )
        )

        for (call in winner.plannedMutations) {
            executeToolWithPolicy(
                call = call,
                folderUri = folderUri,
                extraFolders = extraFolders,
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
        fileTreeSnapshot: String,
        previousProposal: String,
        folderUri: Uri,
        extraFolders: List<ExtraFolder>,
        recentMemory: String,
        settings: AppSettings,
        onStatusText: (String) -> Unit
    ): ArenaProposal {
        val sys = buildSystemPrompt(settings.targetJdkVersion, extraFolders, recentMemory) +
            "\nТы участник Арены #$agentIndex в роли '$roleName'. " +
            "ОБЯЗАТЕЛЬНО вызови read_file для нужных файлов, а затем вызови write_file или patch_file с реальным кодом, чтобы твоё решение засчиталось в конкурсе."

        val userMsg = buildString {
            append("Задача: $taskPrompt\n\nСтруктура проекта:\n${fileTreeSnapshot.take(2500)}")
            if (previousProposal.isNotBlank()) {
                append("\n\n$previousProposal\nУлучши это решение или предложи более качественное.")
            }
        }

        val conv = JSONArray().put(llmClient.buildUserMessage(settings.provider, userMsg))
        val mutations = mutableListOf<AgentToolCall>()
        val summaries = mutableListOf<String>()
        val allThoughts = StringBuilder()

        for (step in 1..6) {
            val res = llmClient.streamNextStepWithRetry(
                provider = settings.provider,
                apiKey = settings.apiKey,
                customBaseUrl = settings.customBaseUrl,
                modelName = settings.modelName,
                conversation = conv,
                systemPrompt = sys,
                includeTools = true,
                includeThoughts = settings.showThoughts,
                onStatusText = onStatusText
            ).also { r ->
                r.exceptionOrNull()?.let { err -> summaries.add("Ошибка агента: ${err.message}") }
            }.getOrNull() ?: break

            if (!res.thoughts.isNullOrBlank()) allThoughts.appendLine(res.thoughts)
            if (!res.text.isNullOrBlank()) summaries.add(res.text)
            conv.put(res.rawAssistantMessage)

            if (res.toolCalls.isEmpty()) break

            val toolResults = mutableListOf<Pair<AgentToolCall, String>>()
            for (call in res.toolCalls) {
                val output = when (call.name) {
                    "list_files" -> {
                        val (targetUri, rel) = fileManager.resolveFolderUri(folderUri, extraFolders, call.args.optString("path", ""))
                        fileManager.listFiles(targetUri, rel, call.args.optBoolean("recursive", false))
                            .fold(onSuccess = { l -> l.joinToString("\n") { it.relativePath } }, onFailure = { "Ошибка: ${it.message}" })
                    }
                    "read_file" -> {
                        val (targetUri, rel) = fileManager.resolveFolderUri(folderUri, extraFolders, call.args.optString("path", ""))
                        fileManager.readFile(targetUri, rel).getOrElse { "Ошибка: ${it.message}" }
                    }
                    "search_in_files" -> fileManager.searchInFiles(folderUri, call.args.optString("query", ""))
                        .getOrElse { "Ошибка: ${it.message}" }
                    "write_file", "patch_file", "delete_file" -> {
                        mutations.add(call)
                        "Изменение сохранено в заявку на Арену. Можешь завершать или добавить ещё правки."
                    }
                    else -> "Неизвестный инструмент"
                }
                toolResults.add(call to output)
            }
            llmClient.appendToolResults(settings.provider, conv, toolResults)
        }

        return ArenaProposal(
            agentIndex = agentIndex,
            roleName = roleName,
            summary = summaries.lastOrNull() ?: "Подготовлено изменений: ${mutations.size}",
            thoughts = allThoughts.toString().takeIf { it.isNotBlank() },
            plannedMutations = mutations
        )
    }

    private suspend fun judgeArenaProposals(
        taskPrompt: String,
        proposals: List<ArenaProposal>,
        settings: AppSettings,
        onStatusText: (String) -> Unit
    ): Pair<ArenaProposal, String> {
        val sb = StringBuilder("Задача: $taskPrompt\n\nРешения финалистов:\n")
        proposals.forEachIndexed { idx, p ->
            val changes = p.plannedMutations.joinToString("; ") { call ->
                val path = call.args.optString("path")
                val body = call.args.optString("content", call.args.optString("replacement_text")).take(400)
                "${call.name}($path): $body"
            }
            sb.append("[$idx] Агент #${p.agentIndex} (${p.roleName}): ${p.summary.take(350)}\nИзменения: $changes\n\n")
        }
        sb.append("Выбери лучший вариант и верни СТРОГО JSON: {\"winnerIndex\": 0, \"reason\": \"краткое объяснение на русском\"}")

        val conv = JSONArray().put(llmClient.buildUserMessage(settings.provider, sb.toString()))
        val res = llmClient.streamNextStepWithRetry(
            provider = settings.provider,
            apiKey = settings.apiKey,
            customBaseUrl = settings.customBaseUrl,
            modelName = settings.modelName,
            conversation = conv,
            systemPrompt = "Ты строгий технический судья. Отвечай только валидным JSON.",
            includeTools = false,
            includeThoughts = false,
            onStatusText = onStatusText
        ).getOrNull()

        return runCatching {
            val raw = res?.text.orEmpty()
            val obj = JSONObject("{${raw.substringAfter("{").substringBeforeLast("}")}}")
            val idx = obj.optInt("winnerIndex", 0).coerceIn(0, proposals.lastIndex)
            val reason = obj.optString("reason", "Наиболее полное и чистое решение.")
            proposals[idx] to reason
        }.getOrElse {
            val best = proposals.maxByOrNull { it.plannedMutations.size } ?: proposals.first()
            best to "Выбран участник с наиболее полным набором изменений."
        }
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
        call: AgentToolCall,
        folderUri: Uri,
        extraFolders: List<ExtraFolder>,
        autoApprove: Boolean,
        onMessage: (ChatMessage) -> Unit,
        onUpdateMessage: (String, (ChatMessage) -> ChatMessage) -> Unit,
        onPendingApproval: (PendingApproval?) -> Unit,
        onFilesChanged: () -> Unit
    ): String {
        val args = call.args
        return when (call.name) {
            "list_files" -> {
                val (targetUri, rel) = fileManager.resolveFolderUri(folderUri, extraFolders, args.optString("path", ""))
                val recursive = args.optBoolean("recursive", false)
                fileManager.listFiles(targetUri, rel, recursive).fold(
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
                val rawPath = args.optString("path", "")
                val (targetUri, rel) = fileManager.resolveFolderUri(folderUri, extraFolders, rawPath)
                fileManager.readFile(targetUri, rel).fold(onSuccess = { it }, onFailure = { "Ошибка: ${it.message}" })
            }

            "search_in_files" -> {
                val query = args.optString("query", "")
                fileManager.searchInFiles(folderUri, query).fold(onSuccess = { it }, onFailure = { "Ошибка: ${it.message}" })
            }

            "write_file" -> {
                val rawPath = args.optString("path", "")
                val (targetUri, rel) = fileManager.resolveFolderUri(folderUri, extraFolders, rawPath)
                val newContent = args.optString("content", "")
                val oldRes = fileManager.readFile(targetUri, rel, 200_000)
                val existed = oldRes.isSuccess
                val oldContent = oldRes.getOrDefault("")
                val diff = fileManager.computeDiffResult(oldContent, newContent)

                val approved = requestApprovalIfNeeded(
                    autoApprove, "Запись: $rawPath", rawPath, diff.preview, diff.addedLines, diff.removedLines,
                    onMessage, onUpdateMessage, onPendingApproval
                )
                if (!approved) return "Пользователь отклонил запись $rawPath."
                fileManager.writeFile(targetUri, rel, newContent).fold(
                    onSuccess = {
                        onFilesChanged()
                        onMessage(
                            ChatMessage(
                                role = MessageRole.FILE_CHANGE,
                                text = "Изменён",
                                filePath = rawPath,
                                diffPreview = diff.preview,
                                addedLines = diff.addedLines,
                                removedLines = diff.removedLines,
                                originalContent = if (existed) oldContent else null
                            )
                        )
                        it
                    },
                    onFailure = { "Ошибка: ${it.message}" }
                )
            }

            "patch_file" -> {
                val rawPath = args.optString("path", "")
                val (targetUri, rel) = fileManager.resolveFolderUri(folderUri, extraFolders, rawPath)
                val target = args.optString("target_text", "")
                val replacement = args.optString("replacement_text", "")
                val oldContent = fileManager.readFile(targetUri, rel, 200_000).getOrNull()
                val diff = fileManager.computeDiffResult(target, replacement)

                val approved = requestApprovalIfNeeded(
                    autoApprove, "Патч: $rawPath", rawPath, diff.preview, diff.addedLines, diff.removedLines,
                    onMessage, onUpdateMessage, onPendingApproval
                )
                if (!approved) return "Пользователь отклонил патч $rawPath."
                fileManager.patchFile(targetUri, rel, target, replacement).fold(
                    onSuccess = {
                        onFilesChanged()
                        onMessage(
                            ChatMessage(
                                role = MessageRole.FILE_CHANGE,
                                text = "Патч",
                                filePath = rawPath,
                                diffPreview = diff.preview,
                                addedLines = diff.addedLines,
                                removedLines = diff.removedLines,
                                originalContent = oldContent
                            )
                        )
                        it
                    },
                    onFailure = { "Ошибка: ${it.message}" }
                )
            }

            "delete_file" -> {
                val rawPath = args.optString("path", "")
                val (targetUri, rel) = fileManager.resolveFolderUri(folderUri, extraFolders, rawPath)
                val oldContent = fileManager.readFile(targetUri, rel, 200_000).getOrNull()
                val removedCount = if (oldContent.isNullOrEmpty()) 1 else oldContent.lines().size

                val approved = requestApprovalIfNeeded(
                    autoApprove, "Удаление: $rawPath", rawPath, "- Удалить $rawPath", 0, removedCount,
                    onMessage, onUpdateMessage, onPendingApproval
                )
                if (!approved) return "Пользователь отклонил удаление $rawPath."
                fileManager.deleteFile(targetUri, rel).fold(
                    onSuccess = {
                        onFilesChanged()
                        onMessage(
                            ChatMessage(
                                role = MessageRole.FILE_CHANGE,
                                text = "Удалён",
                                filePath = rawPath,
                                diffPreview = "- Удалён файл $rawPath",
                                addedLines = 0,
                                removedLines = removedCount,
                                originalContent = oldContent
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
            removedLines = removedLines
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

    private fun resolveAtFileMentions(
        prompt: String,
        folderUri: Uri,
        extraFolders: List<ExtraFolder>
    ): String {
        val tokens = Regex("@([A-Za-z0-9_./-]+)").findAll(prompt)
            .map { it.groupValues[1] }
            .distinct()
            .take(4)
            .toList()
        if (tokens.isEmpty()) return prompt

        val sb = StringBuilder(prompt)
        tokens.forEach { pathToken ->
            val (targetUri, rel) = fileManager.resolveFolderUri(folderUri, extraFolders, "@$pathToken")
            val content = fileManager.readFile(targetUri, rel, 20_000).getOrNull()
                ?: fileManager.readFile(folderUri, pathToken, 20_000).getOrNull()
            if (content != null) {
                sb.append("\n\n[Упомянутый файл @$pathToken]:\n$content")
            }
        }
        return sb.toString()
    }

    private fun formatArgs(call: AgentToolCall): String {
        val keys = call.args.keys().asSequence().toList()
        return keys.joinToString(", ") { key ->
            val v = call.args.opt(key)?.toString().orEmpty()
            val shortV = if (v.length > 60) v.take(60) + "..." else v
            "$key=$shortV"
        }
    }
}
