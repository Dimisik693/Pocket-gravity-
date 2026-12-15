package com.pocketgravity.ide.model

import android.net.Uri
import java.util.UUID

enum class MessageRole {
    USER,
    ASSISTANT,
    TOOL_CALL,
    TOOL_RESULT,
    FILE_CHANGE,
    DIFF_APPROVAL,
    ARENA_SUMMARY,
    ERROR
}

enum class AttachmentKind {
    FILE,
    IMAGE,
    VIDEO
}

data class ChatAttachment(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val mimeType: String,
    val kind: AttachmentKind,
    val textContent: String? = null,
    val base64Data: String? = null,
    val sizeBytes: Long = 0L
)

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: MessageRole,
    val text: String,
    val thoughts: String? = null,
    val toolName: String? = null,
    val diffPreview: String? = null,
    val filePath: String? = null,
    val addedLines: Int = 0,
    val removedLines: Int = 0,
    val isResolved: Boolean = false,
    val isApproved: Boolean = false,
    val isStreaming: Boolean = false,
    val attachmentNames: List<String> = emptyList(),
    val originalContent: String? = null,
    val isReverted: Boolean = false
)

data class ChatSession(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "Новый чат",
    val updatedAt: Long = System.currentTimeMillis(),
    val messages: List<ChatMessage> = emptyList()
)

data class ExtraFolder(
    val alias: String,
    val name: String,
    val uri: Uri
)

data class FileItem(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long
)

enum class LlmProvider(val displayName: String) {
    OPENCODE_FREE("OpenCode Free (Без ключа)"),
    NVIDIA("NVIDIA NIM"),
    GEMINI("Google AI (Gemini)"),
    OPENAI("OpenAI"),
    ANTHROPIC("Anthropic (Claude)"),
    GROQ("Groq"),
    OPENROUTER("OpenRouter"),
    DEEPSEEK("DeepSeek"),
    XAI("xAI (Grok)"),
    CLOUDFLARE_WORKERS_AI("Cloudflare Workers AI"),
    CLOUDFLARE_AI_GATEWAY("Cloudflare AI (Gateway)"),
    CUSTOM("Custom OpenAI-API")
}

data class ModelOption(
    val id: String,
    val displayName: String,
    val provider: LlmProvider,
    val isPaidOnly: Boolean,
    val description: String
)

enum class ApiKeyTier {
    UNKNOWN,
    FREE,
    PAID
}

data class AppSettings(
    val apiKey: String = "",
    val provider: LlmProvider = LlmProvider.OPENCODE_FREE,
    val customBaseUrl: String = "",
    val cloudflareAccountId: String = "",
    val cloudflareGatewayId: String = "",
    val modelName: String = "big-pickle",
    val autoApproveWrites: Boolean = true,
    val showThoughts: Boolean = true,
    val maxSteps: Int = 15,
    val targetJdkVersion: Int = 17
)

data class PendingApproval(
    val messageId: String,
    val actionTitle: String,
    val filePath: String,
    val diffText: String
)

data class DiffResult(
    val addedLines: Int,
    val removedLines: Int,
    val preview: String
)

data class UsageStats(
    val fiveHourCount: Int = 0,
    val weeklyCount: Int = 0,
    val monthlyCount: Int = 0,
    val fiveHourPercent: Int = 0,
    val weeklyPercent: Int = 0,
    val monthlyPercent: Int = 0
)

data class ApiProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val apiKey: String,
    val provider: LlmProvider,
    val customBaseUrl: String = "",
    val cloudflareAccountId: String = "",
    val cloudflareGatewayId: String = "",
    val modelName: String,
    val cachedModels: List<String> = emptyList()
)
