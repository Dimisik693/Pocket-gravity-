package com.pocketgravity.ide.agent

import android.net.Uri
import com.pocketgravity.ide.api.AgentToolCall
import com.pocketgravity.ide.api.LlmTurnResult
import com.pocketgravity.ide.model.LlmProvider
import com.pocketgravity.ide.api.UniversalLlmClient
import com.pocketgravity.ide.files.SafFileManager
import com.pocketgravity.ide.model.ApiProfile
import com.pocketgravity.ide.model.AppSettings
import com.pocketgravity.ide.model.AttachmentKind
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

    private fun profileSignature(
        provider: LlmProvider,
        apiKey: String,
        customBaseUrl: String,
        cloudflareAccountId: String,
        cloudflareGatewayId: String,
        modelName: String
    ): String = "${provider.name}|${apiKey.trim()}|${customBaseUrl.trim()}|${cloudflareAccountId.trim()}|${cloudflareGatewayId.trim()}|${modelName.trim()}"

    private fun isRateLimit429(errMsg: String): Boolean {
        val lower = errMsg.lowercase()
        return lower.contains("429") ||
            lower.contains("503") ||
            lower.contains("403") ||
            lower.contains("504") ||
            lower.contains("408") ||
            lower.contains("лимит") ||
            lower.contains("rate limit") ||
            lower.contains("rate_limit") ||
            lower.contains("too many requests") ||
            lower.contains("quota") ||
            lower.contains("service unavailable") ||
            lower.contains("overloaded") ||
            lower.contains("forbidden") ||
            lower.contains("permission_denied") ||
            lower.contains("недоступен напрямую") ||
            lower.contains("timeout") ||
            lower.contains("timed out") ||
            lower.contains("таймаут") ||
            lower.contains("deadline exceeded")
    }

    private fun errorCodeLabel(errMsg: String): String {
        val lower = errMsg.lowercase()
        return when {
            lower.contains("timeout") || lower.contains("timed out") || lower.contains("таймаут") ||
                lower.contains("deadline exceeded") || lower.contains("504") || lower.contains("408") -> "Таймаут"
            lower.contains("503") || lower.contains("service unavailable") || lower.contains("overloaded") -> "Ошибка 503"
            lower.contains("403") || lower.contains("forbidden") || lower.contains("недоступен напрямую") -> "Ошибка 403"
            else -> "Лимит 429"
        }
    }

    private fun chooseBestModelForTask(
        profile: ApiProfile,
        taskPrompt: String,
        hasMedia: Boolean
    ): String {
        val pool = profile.cachedModels
        if (pool.isEmpty()) return profile.modelName

        val lowerTask = taskPrompt.lowercase()
        val isCodingOrHeavy = lowerTask.contains("/agent") ||
            lowerTask.length > 160 ||
            listOf("код", "файл", "исправ", "создай", "напиши", "добав", "рефактор", "баг", "ошиб", "класс", "функц", "fix", "code", "create", "implement", "refactor", "build", "debug")
                .any { lowerTask.contains(it) }

        if (hasMedia) {
            val visionPrefs = listOf("gemini-2.5-flash", "gemini-4", "gpt-4o", "claude", "omni", "vision", "-vl")
            visionPrefs.forEach { kw ->
                pool.firstOrNull { it.contains(kw, ignoreCase = true) }?.let { return it }
            }
        }

        if (isCodingOrHeavy) {
            val codingPrefs = listOf(
                "coder", "deepseek-r1", "deepseek-chat", "claude-sonnet", "claude-3-7",
                "qwen2.5-coder", "llama-3.3-70b", "gpt-4.1", "gpt-4o", "o4-mini",
                "gemini-4-neon", "gemini-4-hydrogen", "gemini-2.5-pro", "gemini-2.5-flash",
                "grok-3", "big-pickle"
            )
            codingPrefs.forEach { kw ->
                pool.firstOrNull { it.contains(kw, ignoreCase = true) }?.let { return it }
            }
        } else {
            val fastPrefs = listOf("flash-lite", "flash", "mini", "8b", "haiku", "big-pickle")
            fastPrefs.forEach { kw ->
                pool.firstOrNull { it.contains(kw, ignoreCase = true) }?.let { return it }
            }
        }

        return if (profile.modelName.isNotBlank() && pool.contains(profile.modelName)) profile.modelName else pool.first()
    }

    private fun buildAssistantMessageForProvider(provider: LlmProvider, turn: LlmTurnResult): JSONObject {
        return when (provider) {
            LlmProvider.GEMINI -> {
                val parts = JSONArray()
                if (!turn.text.isNullOrBlank()) {
                    parts.put(JSONObject().put("text", turn.text))
                }
                turn.toolCalls.forEach { call ->
                    parts.put(JSONObject().put("functionCall", JSONObject().apply {
                        put("name", call.name)
                        put("args", call.args)
                    }))
                }
                JSONObject().put("role", "model").put("parts", parts)
            }
            LlmProvider.ANTHROPIC -> {
                val content = JSONArray()
                if (!turn.text.isNullOrBlank()) {
                    content.put(JSONObject().put("type", "text").put("text", turn.text))
                }
                turn.toolCalls.forEach { call ->
                    content.put(JSONObject().apply {
                        put("type", "tool_use")
                        put("id", call.id)
                        put("name", call.name)
                        put("input", call.args)
                    })
                }
                JSONObject().put("role", "assistant").put("content", content)
            }
            else -> {
                JSONObject().apply {
                    put("role", "assistant")
                    put("content", turn.text?.ifBlank { null } ?: JSONObject.NULL)
                    if (turn.toolCalls.isNotEmpty()) {
                        put("tool_calls", JSONArray().apply {
                            turn.toolCalls.forEach { c ->
                                put(JSONObject().apply {
                                    put("id", c.id)
                                    put("type", "function")
                                    put("function", JSONObject().put("name", c.name).put("arguments", c.args.toString()))
                                })
                            }
                        })
                    }
                }
            }
        }
    }

    private fun buildConversationHistory(
        provider: LlmProvider,
        priorMessages: List<ChatMessage>,
        currentUserPrompt: String,
        attachments: List<ChatAttachment>,
        stepEvents: List<Pair<LlmTurnResult, List<Pair<AgentToolCall, String>>>> = emptyList()
    ): JSONArray {
        val arr = JSONArray()
        val relevant = priorMessages.filter {
            it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT || it.role == MessageRole.FILE_CHANGE
        }
        relevant.forEach { msg ->
            when (msg.role) {
                MessageRole.USER -> arr.put(llmClient.buildUserMessage(provider, msg.text))
                MessageRole.ASSISTANT -> {
                    if (msg.text.isNotBlank()) {
                        when (provider) {
                            LlmProvider.GEMINI -> arr.put(
                                JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("text", msg.text)))
                            )
                            LlmProvider.ANTHROPIC -> arr.put(
                                JSONObject().put("role", "assistant").put("content", JSONArray().put(JSONObject().put("type", "text").put("text", msg.text)))
                            )
                            else -> arr.put(JSONObject().put("role", "assistant").put("content", msg.text))
                        }
                    }
                }
                MessageRole.FILE_CHANGE -> {
                    val note = "[Система: изменён файл ${msg.filePath} (+${msg.addedLines} -${msg.removedLines})]"
                    arr.put(llmClient.buildUserMessage(provider, note))
                }
                else -> {}
            }
        }
        arr.put(llmClient.buildUserMessage(provider, currentUserPrompt, attachments))
        stepEvents.forEach { (turn, toolResults) ->
            arr.put(buildAssistantMessageForProvider(provider, turn))
            if (toolResults.isNotEmpty()) {
                llmClient.appendToolResults(provider, arr, toolResults)
            }
        }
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
        onProfileSwitched: (AppSettings) -> Unit = {},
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
                fallbackProfiles = fallbackProfiles,
                autoFallback429 = autoFallback429,
                onProfileSwitched = onProfileSwitched,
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
        val stepEvents = mutableListOf<Pair<LlmTurnResult, List<Pair<AgentToolCall, String>>>>()
        var conversation = buildConversationHistory(activeSettings.provider, priorMessages, resolvedPrompt, attachments, stepEvents)
        val sysPrompt = buildSystemPrompt(activeSettings.targetJdkVersion, extraFolders, recentChatsMemory)
        val exhaustedSignatures = mutableSetOf<String>()

        for (step in 1..activeSettings.maxSteps) {
            onStatusText("Думает...")
            val streamMsg = ChatMessage(role = MessageRole.ASSISTANT, text = "", isStreaming = true)
            var streamInserted = false

            val currentSig = profileSignature(
                activeSettings.provider,
                activeSettings.apiKey,
                activeSettings.customBaseUrl,
                activeSettings.cloudflareAccountId,
                activeSettings.cloudflareGatewayId,
                activeSettings.modelName
            )
            val remainingFallbacks = if (autoFallback429) {
                fallbackProfiles.filter {
                    val sig = profileSignature(it.provider, it.apiKey, it.customBaseUrl, it.cloudflareAccountId, it.cloudflareGatewayId, it.modelName)
                    sig != currentSig && sig !in exhaustedSignatures
                }
            } else emptyList()

            var attemptResult = llmClient.streamNextStepWithRetry(
                provider = activeSettings.provider,
                apiKey = activeSettings.apiKey,
                customBaseUrl = activeSettings.customBaseUrl,
                modelName = activeSettings.modelName,
                conversation = conversation,
                systemPrompt = sysPrompt,
                includeTools = true,
                includeThoughts = activeSettings.showThoughts,
                cloudflareAccountId = activeSettings.cloudflareAccountId,
                cloudflareGatewayId = activeSettings.cloudflareGatewayId,
                skipWaitOn429 = remainingFallbacks.isNotEmpty(),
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
                if (isRateLimit429(errMsg)) {
                    exhaustedSignatures.add(currentSig)
                    for ((idx, alt) in remainingFallbacks.withIndex()) {
                        val altSig = profileSignature(alt.provider, alt.apiKey, alt.customBaseUrl, alt.cloudflareAccountId, alt.cloudflareGatewayId, alt.modelName)
                        exhaustedSignatures.add(altSig)
                        onStatusText("${errorCodeLabel(errMsg)} — сразу переключаюсь на «${alt.name}»...")

                        val chosenModel = chooseBestModelForTask(
                            profile = alt,
                            taskPrompt = userPrompt,
                            hasMedia = attachments.any { it.kind == AttachmentKind.IMAGE || it.kind == AttachmentKind.VIDEO }
                        )
                        val altSettings = activeSettings.copy(
                            apiKey = alt.apiKey,
                            provider = alt.provider,
                            customBaseUrl = alt.customBaseUrl,
                            cloudflareAccountId = alt.cloudflareAccountId,
                            cloudflareGatewayId = alt.cloudflareGatewayId,
                            modelName = chosenModel
                        )
                        val altConversation = buildConversationHistory(
                            provider = altSettings.provider,
                            priorMessages = priorMessages,
                            currentUserPrompt = resolvedPrompt,
                            attachments = attachments,
                            stepEvents = stepEvents
                        )
                        val hasMoreAfter = idx < remainingFallbacks.lastIndex

                        val altRes = llmClient.streamNextStepWithRetry(
                            provider = altSettings.provider,
                            apiKey = altSettings.apiKey,
                            customBaseUrl = altSettings.customBaseUrl,
                            modelName = altSettings.modelName,
                            conversation = altConversation,
                            systemPrompt = sysPrompt,
                            includeTools = true,
                            includeThoughts = altSettings.showThoughts,
                            cloudflareAccountId = altSettings.cloudflareAccountId,
                            cloudflareGatewayId = altSettings.cloudflareGatewayId,
                            skipWaitOn429 = hasMoreAfter,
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
                            conversation = altConversation
                            attemptResult = altRes
                            onProfileSwitched(altSettings)
                            onMessage(
                                ChatMessage(
                                    role = MessageRole.ASSISTANT,
                                    text = "⚡ ${errorCodeLabel(errMsg)} — сразу переключено на «${alt.name}» ($chosenModel), продолжаю задачу."
                                )
                            )
                            break
                        } else {
                            attemptResult = altRes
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
                    autoApprove = activeSettings.autoApproveWrites,
                    onMessage = onMessage,
                    onUpdateMessage = onUpdateMessage,
                    onPendingApproval = onPendingApproval,
                    onFilesChanged = onFilesChanged
                )
                toolResults.add(call to output)
            }

            stepEvents.add(turnResult to toolResults)
            llmClient.appendToolResults(activeSettings.provider, conversation, toolResults)
        }

        onStatusText("")
        onMessage(ChatMessage(role = MessageRole.ERROR, text = "Достигнут лимит шагов агента (${activeSettings.maxSteps})."))
    }

    private suspend fun callSimpleWith429Fallback(
        initialSettings: AppSettings,
        fallbackProfiles: List<ApiProfile>,
        autoFallback429: Boolean,
        promptText: String,
        attachments: List<ChatAttachment> = emptyList(),
        systemPrompt: String,
        includeTools: Boolean = false,
        onStatusText: (String) -> Unit
    ): Pair<Result<LlmTurnResult>, AppSettings> {
        var active = initialSettings
        val conv = JSONArray().put(llmClient.buildUserMessage(active.provider, promptText, attachments))
        val curSig = profileSignature(active.provider, active.apiKey, active.customBaseUrl, active.cloudflareAccountId, active.cloudflareGatewayId, active.modelName)
        val alts = if (autoFallback429) {
            fallbackProfiles.filter {
                profileSignature(it.provider, it.apiKey, it.customBaseUrl, it.cloudflareAccountId, it.cloudflareGatewayId, it.modelName) != curSig
            }
        } else emptyList()

        var res = llmClient.streamNextStepWithRetry(
            provider = active.provider,
            apiKey = active.apiKey,
            customBaseUrl = active.customBaseUrl,
            modelName = active.modelName,
            conversation = conv,
            systemPrompt = systemPrompt,
            includeTools = includeTools,
            includeThoughts = false,
            cloudflareAccountId = active.cloudflareAccountId,
            cloudflareGatewayId = active.cloudflareGatewayId,
            skipWaitOn429 = alts.isNotEmpty(),
            onStatusText = onStatusText
        )
        if (res.isFailure && autoFallback429 && isRateLimit429(res.exceptionOrNull()?.message.orEmpty())) {
            for ((idx, alt) in alts.withIndex()) {
                val errCode = errorCodeLabel(res.exceptionOrNull()?.message.orEmpty())
                onStatusText("$errCode в Арене — переключаюсь на «${alt.name}»...")
                val chosenModel = chooseBestModelForTask(alt, promptText, attachments.isNotEmpty())
                val altSettings = active.copy(
                    apiKey = alt.apiKey,
                    provider = alt.provider,
                    customBaseUrl = alt.customBaseUrl,
                    cloudflareAccountId = alt.cloudflareAccountId,
                    cloudflareGatewayId = alt.cloudflareGatewayId,
                    modelName = chosenModel
                )
                val altConv = JSONArray().put(llmClient.buildUserMessage(altSettings.provider, promptText, attachments))
                val altRes = llmClient.streamNextStepWithRetry(
                    provider = altSettings.provider,
                    apiKey = altSettings.apiKey,
                    customBaseUrl = altSettings.customBaseUrl,
                    modelName = altSettings.modelName,
                    conversation = altConv,
                    systemPrompt = systemPrompt,
                    includeTools = includeTools,
                    includeThoughts = false,
                    cloudflareAccountId = altSettings.cloudflareAccountId,
                    cloudflareGatewayId = altSettings.cloudflareGatewayId,
                    skipWaitOn429 = idx < alts.lastIndex,
                    onStatusText = onStatusText
                )
                if (altRes.isSuccess) {
                    active = altSettings
                    res = altRes
                    break
                }
                res = altRes
            }
        }
        return res to active
    }

    private suspend fun runArenaMode(
        taskPrompt: String,
        attachments: List<ChatAttachment>,
        recentChatsMemory: String,
        folderUri: Uri,
        extraFolders: List<ExtraFolder>,
        settings: AppSettings,
        fallbackProfiles: List<ApiProfile>,
        autoFallback429: Boolean,
        onProfileSwitched: (AppSettings) -> Unit,
        onStatusText: (String) -> Unit,
        onMessage: (ChatMessage) -> Unit,
        onUpdateMessage: (String, (ChatMessage) -> ChatMessage) -> Unit,
        onPendingApproval: (PendingApproval?) -> Unit,
        onFilesChanged: () -> Unit
    ) {
        onStatusText("Арена: анализ проекта и планирование агентов...")
        val resolvedTask = resolveAtFileMentions(taskPrompt, folderUri, extraFolders)
        val fileTree = fileManager.listFiles(folderUri, "", recursive = true, maxDepth = 3)
            .getOrDefault(emptyList())
            .joinToString("\n") { if (it.isDirectory) "[DIR] ${it.relativePath}" else it.relativePath }

        var activeSettings = settings
        val planPrompt =
            "Оцени сложность задачи и выбери число конкурирующих агентов от 2 до 5 (оптимально 2-3 для скорости). " +
            "Верни СТРОГО JSON: {\"count\": 3, \"roles\": [\"Архитектор\", \"Инженер\", \"Ревьюер\"]}.\n" +
            "Задача: $resolvedTask\nФайлы:\n${fileTree.take(3000)}"

        val (planResult, postPlanSettings) = callSimpleWith429Fallback(
            initialSettings = activeSettings,
            fallbackProfiles = fallbackProfiles,
            autoFallback429 = autoFallback429,
            promptText = planPrompt,
            attachments = attachments,
            systemPrompt = "Ты оркестратор Арены ИИ-агентов. Отвечай только валидным JSON.",
            includeTools = false,
            onStatusText = onStatusText
        )
        if (postPlanSettings != activeSettings) {
            activeSettings = postPlanSettings
            onProfileSwitched(activeSettings)
        }
        val planRes = planResult.getOrElse {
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

            val (agentResult, updatedSettings) = runSingleArenaContestant(
                agentIndex = idx + 1,
                roleName = roleName,
                taskPrompt = resolvedTask,
                fileTreeSnapshot = fileTree,
                previousProposal = bestSoFarText,
                folderUri = folderUri,
                extraFolders = extraFolders,
                recentMemory = recentChatsMemory,
                settings = activeSettings,
                fallbackProfiles = fallbackProfiles,
                autoFallback429 = autoFallback429,
                onStatusText = { subStatus -> onStatusText("Агент ${idx + 1}/$agentCount ($roleName): $subStatus") }
            )
            if (updatedSettings != activeSettings) {
                activeSettings = updatedSettings
                onProfileSwitched(activeSettings)
            }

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
            onMessage(ChatMessage(role = MessageRole.ERROR, text = "Ни один агент не вызвал write_file или patch_file. Попробуйте уточнить задачу или использовать обычный режим."))
            return
        }

        onStatusText("Арена: Судья оценивает ${validProposals.size} решений...")
        val (winner, reason) = judgeArenaProposals(resolvedTask, validProposals, activeSettings, fallbackProfiles, autoFallback429, onStatusText)

        onMessage(
            ChatMessage(
                role = MessageRole.ARENA_SUMMARY,
                text = "Победитель Арены: Агент #${winner.agentIndex} (${winner.roleName}).\nПричина: $reason\nПрименяю изменения (${winner.plannedMutations.size})..."
            )
        )

        var appliedCount = 0
        for (call in winner.plannedMutations) {
            val out = executeToolWithPolicy(
                call = call,
                folderUri = folderUri,
                extraFolders = extraFolders,
                autoApprove = activeSettings.autoApproveWrites,
                onMessage = onMessage,
                onUpdateMessage = onUpdateMessage,
                onPendingApproval = onPendingApproval,
                onFilesChanged = onFilesChanged
            )
            if (out.startsWith("Ошибка:") || out.startsWith("Пользователь отклонил")) {
                onMessage(ChatMessage(role = MessageRole.ERROR, text = "${call.name}(${call.args.optString("path")}): $out"))
            } else {
                appliedCount++
            }
        }
        onFilesChanged()
        if (appliedCount == 0) {
            onMessage(ChatMessage(role = MessageRole.ERROR, text = "Не удалось применить изменения победителя Арены."))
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
        fallbackProfiles: List<ApiProfile>,
        autoFallback429: Boolean,
        onStatusText: (String) -> Unit
    ): Pair<ArenaProposal, AppSettings> {
        val sys = buildSystemPrompt(settings.targetJdkVersion, extraFolders, recentMemory) +
            "\nТы участник Арены #$agentIndex в роли '$roleName'. " +
            "ОБЯЗАТЕЛЬНО изучи нужные файлы через read_file и вызови write_file или patch_file с готовым кодом — без вызова write_file/patch_file решение не будет применено!"

        val userMsg = buildString {
            append("Задача: $taskPrompt\n\nСтруктура проекта:\n${fileTreeSnapshot.take(2500)}")
            if (previousProposal.isNotBlank()) {
                append("\n\n$previousProposal\nУлучши это решение или предложи более качественное.")
            }
        }

        var activeSettings = settings
        val stepEvents = mutableListOf<Pair<LlmTurnResult, List<Pair<AgentToolCall, String>>>>()
        var conv = JSONArray().put(llmClient.buildUserMessage(activeSettings.provider, userMsg))
        val mutations = mutableListOf<AgentToolCall>()
        val virtualEdits = mutableMapOf<String, String>()
        val summaries = mutableListOf<String>()
        val allThoughts = StringBuilder()
        val maxArenaSteps = activeSettings.maxSteps.coerceIn(8, 12)
        val exhausted = mutableSetOf<String>()

        for (step in 1..maxArenaSteps) {
            if (step == maxArenaSteps - 1 && mutations.isEmpty()) {
                val nudge = "Осталось 2 шага! Немедленно вызови write_file или patch_file, чтобы внести изменения."
                conv.put(llmClient.buildUserMessage(activeSettings.provider, nudge))
            }

            val curSig = profileSignature(activeSettings.provider, activeSettings.apiKey, activeSettings.customBaseUrl, activeSettings.cloudflareAccountId, activeSettings.cloudflareGatewayId, activeSettings.modelName)
            val alts = if (autoFallback429) {
                fallbackProfiles.filter {
                    val sig = profileSignature(it.provider, it.apiKey, it.customBaseUrl, it.cloudflareAccountId, it.cloudflareGatewayId, it.modelName)
                    sig != curSig && sig !in exhausted
                }
            } else emptyList()

            var resAttempt = llmClient.streamNextStepWithRetry(
                provider = activeSettings.provider,
                apiKey = activeSettings.apiKey,
                customBaseUrl = activeSettings.customBaseUrl,
                modelName = activeSettings.modelName,
                conversation = conv,
                systemPrompt = sys,
                includeTools = true,
                includeThoughts = activeSettings.showThoughts,
                cloudflareAccountId = activeSettings.cloudflareAccountId,
                cloudflareGatewayId = activeSettings.cloudflareGatewayId,
                skipWaitOn429 = alts.isNotEmpty(),
                onStatusText = onStatusText
            )

            if (resAttempt.isFailure && autoFallback429 && isRateLimit429(resAttempt.exceptionOrNull()?.message.orEmpty())) {
                exhausted.add(curSig)
                for ((idx, alt) in alts.withIndex()) {
                    val altSig = profileSignature(alt.provider, alt.apiKey, alt.customBaseUrl, alt.cloudflareAccountId, alt.cloudflareGatewayId, alt.modelName)
                    exhausted.add(altSig)
                    val errCode = errorCodeLabel(resAttempt.exceptionOrNull()?.message.orEmpty())
                    onStatusText("$errCode — переключаюсь на «${alt.name}»...")
                    val chosenModel = chooseBestModelForTask(alt, taskPrompt, false)
                    val altSettings = activeSettings.copy(
                        apiKey = alt.apiKey,
                        provider = alt.provider,
                        customBaseUrl = alt.customBaseUrl,
                        cloudflareAccountId = alt.cloudflareAccountId,
                        cloudflareGatewayId = alt.cloudflareGatewayId,
                        modelName = chosenModel
                    )
                    val altConv = JSONArray().put(llmClient.buildUserMessage(altSettings.provider, userMsg))
                    stepEvents.forEach { (turn, tr) ->
                        altConv.put(buildAssistantMessageForProvider(altSettings.provider, turn))
                        if (tr.isNotEmpty()) llmClient.appendToolResults(altSettings.provider, altConv, tr)
                    }
                    val altRes = llmClient.streamNextStepWithRetry(
                        provider = altSettings.provider,
                        apiKey = altSettings.apiKey,
                        customBaseUrl = altSettings.customBaseUrl,
                        modelName = altSettings.modelName,
                        conversation = altConv,
                        systemPrompt = sys,
                        includeTools = true,
                        includeThoughts = altSettings.showThoughts,
                        cloudflareAccountId = altSettings.cloudflareAccountId,
                        cloudflareGatewayId = altSettings.cloudflareGatewayId,
                        skipWaitOn429 = idx < alts.lastIndex,
                        onStatusText = onStatusText
                    )
                    if (altRes.isSuccess) {
                        activeSettings = altSettings
                        conv = altConv
                        resAttempt = altRes
                        break
                    } else {
                        resAttempt = altRes
                    }
                }
            }

            val res = resAttempt.also { r ->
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
                        val rawPath = call.args.optString("path", "")
                        virtualEdits[rawPath] ?: run {
                            val (targetUri, rel) = fileManager.resolveFolderUri(folderUri, extraFolders, rawPath)
                            fileManager.readFile(targetUri, rel).getOrElse { "Ошибка: ${it.message}" }
                        }
                    }
                    "search_in_files" -> fileManager.searchInFiles(folderUri, call.args.optString("query", ""))
                        .getOrElse { "Ошибка: ${it.message}" }
                    "write_file" -> {
                        val rawPath = call.args.optString("path", "")
                        val content = call.args.optString("content", "")
                        virtualEdits[rawPath] = content
                        mutations.add(call)
                        "Изменение write_file($rawPath) сохранено в заявку на Арену."
                    }
                    "patch_file" -> {
                        val rawPath = call.args.optString("path", "")
                        val target = call.args.optString("target_text", "")
                        val replacement = call.args.optString("replacement_text", "")
                        val current = virtualEdits[rawPath] ?: run {
                            val (targetUri, rel) = fileManager.resolveFolderUri(folderUri, extraFolders, rawPath)
                            fileManager.readFile(targetUri, rel).getOrNull()
                        }
                        if (current == null) {
                            "Ошибка: файл $rawPath не найден."
                        } else if (!current.contains(target)) {
                            "Ошибка: фрагмент target_text не найден в $rawPath. Проверь точный текст через read_file."
                        } else {
                            virtualEdits[rawPath] = current.replaceFirst(target, replacement)
                            mutations.add(call)
                            "Изменение patch_file($rawPath) сохранено в заявку на Арену."
                        }
                    }
                    "delete_file" -> {
                        mutations.add(call)
                        "Изменение delete_file сохранено в заявку на Арену."
                    }
                    else -> "Неизвестный инструмент"
                }
                toolResults.add(call to output)
            }
            stepEvents.add(res to toolResults)
            llmClient.appendToolResults(activeSettings.provider, conv, toolResults)
        }

        return ArenaProposal(
            agentIndex = agentIndex,
            roleName = roleName,
            summary = summaries.lastOrNull() ?: "Подготовлено изменений: ${mutations.size}",
            thoughts = allThoughts.toString().takeIf { it.isNotBlank() },
            plannedMutations = mutations
        ) to activeSettings
    }

    private suspend fun judgeArenaProposals(
        taskPrompt: String,
        proposals: List<ArenaProposal>,
        settings: AppSettings,
        fallbackProfiles: List<ApiProfile>,
        autoFallback429: Boolean,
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

        val (judgeRes, _) = callSimpleWith429Fallback(
            initialSettings = settings,
            fallbackProfiles = fallbackProfiles,
            autoFallback429 = autoFallback429,
            promptText = sb.toString(),
            systemPrompt = "Ты строгий технический судья. Отвечай только валидным JSON.",
            includeTools = false,
            onStatusText = onStatusText
        )
        val res = judgeRes.getOrNull()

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
