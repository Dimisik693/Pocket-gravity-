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

class AgentOrchestrator(
    private val fileManager: SafFileManager,
    private val geminiClient: GeminiAgentClient
) {
    private var approvalDeferred: CompletableDeferred<Boolean>? = null

    fun resolvePendingApproval(approved: Boolean) {
        approvalDeferred?.complete(approved)
        approvalDeferred = null
    }

    suspend fun runTask(
        userPrompt: String,
        folderUri: Uri,
        settings: AppSettings,
        onMessage: (ChatMessage) -> Unit,
        onUpdateMessage: (String, (ChatMessage) -> ChatMessage) -> Unit,
        onPendingApproval: (PendingApproval?) -> Unit,
        onFilesChanged: () -> Unit
    ) {
        val contents = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().put(JSONObject().put("text", userPrompt)))
            })
        }

        for (step in 1..settings.maxSteps) {
            val turnResult = geminiClient.generateNextStep(
                apiKey = settings.apiKey,
                modelName = settings.modelName,
                contents = contents
            ).getOrElse { err ->
                onMessage(ChatMessage(role = MessageRole.ERROR, text = err.message ?: "Ошибка API"))
                return
            }

            contents.put(turnResult.rawModelContent)

            if (!turnResult.text.isNullOrBlank()) {
                onMessage(ChatMessage(role = MessageRole.ASSISTANT, text = turnResult.text))
            }

            if (turnResult.functionCalls.isEmpty()) {
                return
            }

            val responseParts = JSONArray()

            for (call in turnResult.functionCalls) {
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

                onMessage(
                    ChatMessage(
                        role = MessageRole.TOOL_RESULT,
                        toolName = call.name,
                        text = toolOutput.take(300)
                    )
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

        onMessage(
            ChatMessage(
                role = MessageRole.ERROR,
                text = "Достигнут лимит шагов агента (${settings.maxSteps})."
            )
        )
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
                val diff = fileManager.computeDiff(oldContent, newContent)

                val approved = requestApprovalIfNeeded(
                    autoApprove = autoApprove,
                    actionTitle = "Запись файла: $path",
                    filePath = path,
                    diffText = diff,
                    onMessage = onMessage,
                    onUpdateMessage = onUpdateMessage,
                    onPendingApproval = onPendingApproval
                )

                if (!approved) return "Пользователь отклонил запись файла $path."
                fileManager.writeFile(folderUri, path, newContent).fold(
                    onSuccess = { onFilesChanged(); it },
                    onFailure = { "Ошибка: ${it.message}" }
                )
            }

            "patch_file" -> {
                val path = args.optString("path", "")
                val target = args.optString("target_text", "")
                val replacement = args.optString("replacement_text", "")
                val diff = fileManager.computeDiff(target, replacement)

                val approved = requestApprovalIfNeeded(
                    autoApprove = autoApprove,
                    actionTitle = "Патч файла: $path",
                    filePath = path,
                    diffText = diff,
                    onMessage = onMessage,
                    onUpdateMessage = onUpdateMessage,
                    onPendingApproval = onPendingApproval
                )

                if (!approved) return "Пользователь отклонил патч файла $path."
                fileManager.patchFile(folderUri, path, target, replacement).fold(
                    onSuccess = { onFilesChanged(); it },
                    onFailure = { "Ошибка: ${it.message}" }
                )
            }

            "delete_file" -> {
                val path = args.optString("path", "")
                val approved = requestApprovalIfNeeded(
                    autoApprove = autoApprove,
                    actionTitle = "Удаление: $path",
                    filePath = path,
                    diffText = "- Удалить $path",
                    onMessage = onMessage,
                    onUpdateMessage = onUpdateMessage,
                    onPendingApproval = onPendingApproval
                )

                if (!approved) return "Пользователь отклонил удаление $path."
                fileManager.deleteFile(folderUri, path).fold(
                    onSuccess = { onFilesChanged(); it },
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
        onMessage: (ChatMessage) -> Unit,
        onUpdateMessage: (String, (ChatMessage) -> ChatMessage) -> Unit,
        onPendingApproval: (PendingApproval?) -> Unit
    ): Boolean {
        val diffMsg = ChatMessage(
            role = MessageRole.DIFF_APPROVAL,
            text = actionTitle,
            filePath = filePath,
            diffPreview = diffText,
            isResolved = autoApprove,
            isApproved = autoApprove
        )
        onMessage(diffMsg)

        if (autoApprove) return true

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
