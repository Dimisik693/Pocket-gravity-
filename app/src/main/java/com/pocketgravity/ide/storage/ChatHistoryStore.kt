package com.pocketgravity.ide.storage

import android.content.Context
import com.pocketgravity.ide.model.ChatMessage
import com.pocketgravity.ide.model.ChatSession
import com.pocketgravity.ide.model.MessageRole
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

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
                            id = m.optString("id").ifBlank { UUID.randomUUID().toString() },
                            role = role,
                            text = m.optString("text"),
                            thoughts = m.optString("thoughts").takeIf { it.isNotBlank() },
                            toolName = m.optString("toolName").takeIf { it.isNotBlank() },
                            filePath = m.optString("filePath").takeIf { it.isNotBlank() },
                            diffPreview = m.optString("diffPreview").takeIf { it.isNotBlank() },
                            addedLines = m.optInt("addedLines", 0),
                            removedLines = m.optInt("removedLines", 0),
                            isResolved = m.optBoolean("isResolved", true),
                            isApproved = m.optBoolean("isApproved", true),
                            originalContent = if (m.has("originalContent") && !m.isNull("originalContent")) m.getString("originalContent") else null,
                            isReverted = m.optBoolean("isReverted", false)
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

    @Synchronized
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
                                put("diffPreview", m.diffPreview.orEmpty())
                                put("addedLines", m.addedLines)
                                put("removedLines", m.removedLines)
                                put("isResolved", m.isResolved)
                                put("isApproved", m.isApproved)
                                if (m.originalContent != null) put("originalContent", m.originalContent.take(40_000))
                                put("isReverted", m.isReverted)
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

class UsageTracker(context: Context) {
    private val prefs = context.getSharedPreferences("pocket_gravity_usage_v1", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_TIMESTAMPS = "request_timestamps"
        private const val FIVE_HOURS_MS = 5L * 3600L * 1000L
        private const val WEEK_MS = 7L * 24L * 3600L * 1000L
        private const val MONTH_MS = 30L * 24L * 3600L * 1000L

        private const val FIVE_HOUR_LIMIT = 50
        private const val WEEKLY_LIMIT = 500
        private const val MONTHLY_LIMIT = 2000
    }

    @Synchronized
    fun recordRequest() {
        val now = System.currentTimeMillis()
        val list = loadTimestamps(now).toMutableList()
        list.add(now)
        saveTimestamps(list)
    }

    @Synchronized
    fun getStats(): com.pocketgravity.ide.model.UsageStats {
        val now = System.currentTimeMillis()
        val list = loadTimestamps(now)
        val c5h = list.count { now - it <= FIVE_HOURS_MS }
        val c7d = list.count { now - it <= WEEK_MS }
        val c30d = list.count { now - it <= MONTH_MS }
        return com.pocketgravity.ide.model.UsageStats(
            fiveHourCount = c5h,
            weeklyCount = c7d,
            monthlyCount = c30d,
            fiveHourPercent = ((c5h * 100) / FIVE_HOUR_LIMIT).coerceIn(0, 100),
            weeklyPercent = ((c7d * 100) / WEEKLY_LIMIT).coerceIn(0, 100),
            monthlyPercent = ((c30d * 100) / MONTHLY_LIMIT).coerceIn(0, 100)
        )
    }

    @Synchronized
    fun reset() {
        prefs.edit().remove(KEY_TIMESTAMPS).apply()
    }

    private fun loadTimestamps(now: Long): List<Long> {
        val raw = prefs.getString(KEY_TIMESTAMPS, "[]") ?: "[]"
        return runCatching {
            val arr = JSONArray(raw)
            val out = mutableListOf<Long>()
            for (i in 0 until arr.length()) {
                val ts = arr.optLong(i, 0L)
                if (ts > 0L && now - ts <= MONTH_MS) out.add(ts)
            }
            out
        }.getOrDefault(emptyList())
    }

    private fun saveTimestamps(list: List<Long>) {
        val arr = JSONArray()
        list.takeLast(3000).forEach { arr.put(it) }
        prefs.edit().putString(KEY_TIMESTAMPS, arr.toString()).apply()
    }
}

class ApiProfilesStore(context: Context) {
    private val prefs = context.getSharedPreferences("pocket_gravity_profiles_v1", Context.MODE_PRIVATE)

    fun loadProfiles(): List<com.pocketgravity.ide.model.ApiProfile> {
        val raw = prefs.getString("profiles", "[]") ?: "[]"
        return runCatching {
            val arr = JSONArray(raw)
            val list = mutableListOf<com.pocketgravity.ide.model.ApiProfile>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val prov = runCatching {
                    com.pocketgravity.ide.model.LlmProvider.valueOf(obj.getString("provider"))
                }.getOrDefault(com.pocketgravity.ide.model.LlmProvider.GEMINI)
                list.add(
                    com.pocketgravity.ide.model.ApiProfile(
                        id = obj.getString("id"),
                        name = obj.getString("name"),
                        apiKey = obj.optString("apiKey", ""),
                        provider = prov,
                        customBaseUrl = obj.optString("customBaseUrl", ""),
                        cloudflareAccountId = obj.optString("cloudflareAccountId", ""),
                        cloudflareGatewayId = obj.optString("cloudflareGatewayId", ""),
                        modelName = obj.optString("modelName", "gemini-2.5-flash"),
                        cachedModels = obj.optJSONArray("cachedModels")?.let { cmArr ->
                            (0 until cmArr.length()).mapNotNull { idx -> cmArr.optString(idx).takeIf { s -> s.isNotBlank() } }
                        } ?: emptyList()
                    )
                )
            }
            list
        }.getOrDefault(emptyList())
    }

    fun saveProfiles(profiles: List<com.pocketgravity.ide.model.ApiProfile>) {
        val arr = JSONArray()
        profiles.forEach { p ->
            arr.put(JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("apiKey", p.apiKey)
                put("provider", p.provider.name)
                put("customBaseUrl", p.customBaseUrl)
                put("cloudflareAccountId", p.cloudflareAccountId)
                put("cloudflareGatewayId", p.cloudflareGatewayId)
                put("modelName", p.modelName)
                put("cachedModels", JSONArray(p.cachedModels.take(60)))
            })
        }
        prefs.edit().putString("profiles", arr.toString()).apply()
    }
}
