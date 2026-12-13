package com.pocketgravity.ide.model

import java.util.UUID

enum class MessageRole {
    USER,
    ASSISTANT,
    TOOL_CALL,
    TOOL_RESULT,
    DIFF_APPROVAL,
    ERROR
}

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: MessageRole,
    val text: String,
    val toolName: String? = null,
    val diffPreview: String? = null,
    val filePath: String? = null,
    val isResolved: Boolean = false,
    val isApproved: Boolean = false
)

data class FileItem(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long
)

data class AppSettings(
    val apiKey: String = "",
    val modelName: String = "gemini-2.5-flash",
    val autoApproveWrites: Boolean = true,
    val maxSteps: Int = 15
)

data class PendingApproval(
    val messageId: String,
    val actionTitle: String,
    val filePath: String,
    val diffText: String
)
