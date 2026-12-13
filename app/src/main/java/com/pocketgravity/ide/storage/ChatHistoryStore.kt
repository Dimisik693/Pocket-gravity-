package com.pocketgravity.ide.storage

import android.content.Context
import com.pocketgravity.ide.model.ChatMessage
import com.pocketgravity.ide.model.ChatSession
import com.pocketgravity.ide.model.MessageRole
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class ChatHistoryStore(private val context: Context) {

    private val file: File
        get() = File(context.filesDir, "chat_history_v3.json")

    fun loadSessions(): List<ChatSession> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            val list = mutableListOf<ChatSession>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val msgsArr = obj.optJSONArray("messages") ?: JSONArray()
                val msgs = mutableListOf<ChatMessage>()
                for (j in 0 until msgsArr.length()) {
                    val m = msgsArr.getJSONObject(j)
                    val role = runCatching { MessageRole.valueOf(m.getString("role")) }
                        .getOrDefault(MessageRole.ASSISTANT)
                    msgs.add(
                        ChatMessage(
                            id = m.optString("id"),
                            role = role,
                            text = m.optString("text"),
                            thoughts = m.optString("thoughts").takeIf { it.isNotBlank() },
                            toolName = m.optString("toolName").takeIf { it.isNotBlank() },
                            filePath = m.optString("filePath").takeIf { it.isNotBlank() },
                            addedLines = m.optInt("addedLines", 0),
                            removedLines = m.optInt("removedLines", 0),
                            isResolved = m.optBoolean("isResolved", true),
                            isApproved = m.optBoolean("isApproved", true)
                        )
                    )
                }
                list.add(
                    ChatSession(
                        id = obj.getString("id"),
                        title = obj.optString("title", "Чат"),
                        updatedAt = obj.optLong("updatedAt", 0L),
                        messages = msgs
                    )
                )
            }
            list.sortedByDescending { it.updatedAt }
        }.getOrDefault(emptyList())
    }

    fun saveSessions(sessions: List<ChatSession>) {
        runCatching {
            val arr = JSONArray()
            sessions.take(30).forEach { s ->
                val obj = JSONObject().apply {
                    put("id", s.id)
                    put("title", s.title)
                    put("updatedAt", s.updatedAt)
                    put("messages", JSONArray().apply {
                        s.messages.takeLast(120).forEach { m ->
                            put(JSONObject().apply {
                                put("id", m.id)
                                put("role", m.role.name)
                                put("text", m.text)
                                put("thoughts", m.thoughts.orEmpty())
                                put("toolName", m.toolName.orEmpty())
                                put("filePath", m.filePath.orEmpty())
                                put("addedLines", m.addedLines)
                                put("removedLines", m.removedLines)
                                put("isResolved", m.isResolved)
                                put("isApproved", m.isApproved)
                            })
                        }
                    })
                }
                arr.put(obj)
            }
            file.writeText(arr.toString(), Charsets.UTF_8)
        }
    }

    fun buildRecentTwoChatsMemory(
        allSessions: List<ChatSession>,
        currentSessionId: String
    ): String {
        val recent = allSessions
            .filter { it.id != currentSessionId && it.messages.isNotEmpty() }
            .sortedByDescending { it.updatedAt }
            .take(2)

        if (recent.isEmpty()) return ""

        val sb = StringBuilder("\n\n[Память последних ${recent.size} чатов]:\n")
        recent.forEachIndexed { idx, session ->
            sb.append("${idx + 1}. Чат «${session.title}»:\n")
            val highlights = session.messages
                .filter { it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT || it.role == MessageRole.FILE_CHANGE }
                .takeLast(6)
            highlights.forEach { m ->
                when (m.role) {
                    MessageRole.USER -> sb.append("  - Пользователь: ${m.text.take(180)}\n")
                    MessageRole.ASSISTANT -> sb.append("  - Агент: ${m.text.take(220)}\n")
                    MessageRole.FILE_CHANGE -> sb.append("  - Файл ${m.filePath}: +${m.addedLines} -${m.removedLines}\n")
                    else -> {}
                }
            }
        }
        return sb.toString()
    }
}
