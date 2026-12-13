package com.pocketgravity.ide.model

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
    val isStreaming: Boolean = false
)

data class FileItem(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long
)

data class GeminiModelOption(
    val id: String,
    val displayName: String,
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
    val modelName: String = "gemini-4-hydrogen",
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
