package com.pocketgravity.ide.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class GeminiFunctionCall(
    val name: String,
    val args: JSONObject
)

data class GeminiTurnResult(
    val text: String?,
    val functionCalls: List<GeminiFunctionCall>,
    val rawModelContent: JSONObject
)

class GeminiAgentClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun generateNextStep(
        apiKey: String,
        modelName: String,
        contents: JSONArray
    ): Result<GeminiTurnResult> = withContext(Dispatchers.IO) {
        runCatching {
            require(apiKey.isNotBlank()) { "Укажите Gemini API Key в настройках." }

            val url = "https://generativelanguage.googleapis.com/v1beta/models/${modelName.trim()}:generateContent?key=${apiKey.trim()}"

            val bodyJson = JSONObject().apply {
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", SYSTEM_PROMPT)))
                })
                put("contents", contents)
                put("tools", JSONArray().put(JSONObject().put("functionDeclarations", buildToolDeclarations())))
                put("generationConfig", JSONObject().apply {
                    put("temperature", 0.2)
                })
            }

            val request = Request.Builder()
                .url(url)
                .post(bodyJson.toString().toRequestBody(jsonMediaType))
                .build()

            val response = client.newCall(request).execute()
            val responseBody = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                error("API ошибка ${response.code}: $responseBody")
            }

            val root = JSONObject(responseBody)
            val candidates = root.optJSONArray("candidates")
                ?: error("Пустой ответ от модели: $responseBody")
            if (candidates.length() == 0) {
                error("Нет вариантов ответа от модели.")
            }

            val content = candidates.getJSONObject(0).getJSONObject("content")
            val parts = content.optJSONArray("parts") ?: JSONArray()

            val texts = mutableListOf<String>()
            val calls = mutableListOf<GeminiFunctionCall>()

            for (i in 0 until parts.length()) {
                val part = parts.getJSONObject(i)
                if (part.has("text")) {
                    texts.add(part.getString("text"))
                }
                if (part.has("functionCall")) {
                    val fc = part.getJSONObject("functionCall")
                    calls.add(
                        GeminiFunctionCall(
                            name = fc.getString("name"),
                            args = fc.optJSONObject("args") ?: JSONObject()
                        )
                    )
                }
            }

            GeminiTurnResult(
                text = texts.joinToString("\n").takeIf { it.isNotBlank() },
                functionCalls = calls,
                rawModelContent = content
            )
        }
    }

    private fun buildToolDeclarations(): JSONArray = JSONArray().apply {
        put(tool("list_files", "Показать файлы и папки в рабочей директории проекта.", mapOf(
            "path" to prop("string", "Относительный путь к папке (пусто для корня)."),
            "recursive" to prop("boolean", "Если true — показать вложенные папки.")
        ), emptyList()))

        put(tool("read_file", "Прочитать содержимое текстового файла.", mapOf(
            "path" to prop("string", "Относительный путь к файлу.")
        ), listOf("path")))

        put(tool("write_file", "Создать новый файл или полностью перезаписать существующий.", mapOf(
            "path" to prop("string", "Относительный путь к файлу."),
            "content" to prop("string", "Полное новое содержимое файла.")
        ), listOf("path", "content")))

        put(tool("patch_file", "Точечно заменить фрагмент текста в существующем файле.", mapOf(
            "path" to prop("string", "Относительный путь к файлу."),
            "target_text" to prop("string", "Точный фрагмент текста, который нужно заменить."),
            "replacement_text" to prop("string", "Новый текст на замену.")
        ), listOf("path", "target_text", "replacement_text")))

        put(tool("delete_file", "Удалить файл или папку из проекта.", mapOf(
            "path" to prop("string", "Относительный путь для удаления.")
        ), listOf("path")))

        put(tool("search_in_files", "Найти текст по всем файлам проекта.", mapOf(
            "query" to prop("string", "Строка для поиска.")
        ), listOf("query")))
    }

    private fun tool(
        name: String,
        description: String,
        properties: Map<String, JSONObject>,
        required: List<String>
    ): JSONObject = JSONObject().apply {
        put("name", name)
        put("description", description)
        put("parameters", JSONObject().apply {
            put("type", "OBJECT")
            put("properties", JSONObject().apply {
                properties.forEach { (k, v) -> put(k, v) }
            })
            if (required.isNotEmpty()) {
                put("required", JSONArray(required))
            }
        })
    }

    private fun prop(type: String, description: String): JSONObject = JSONObject().apply {
        put("type", type.uppercase())
        put("description", description)
    }

    companion object {
        private const val SYSTEM_PROMPT =
            "Ты — автономный AI IDE агент PocketGravity на Android (аналог Antigravity). " +
            "У тебя есть прямой доступ к выбранной пользователем папке через инструменты list_files, read_file, write_file, patch_file, delete_file и search_in_files. " +
            "Правила работы:\n" +
            "1. Сначала изучи структуру проекта (list_files) и прочитай нужные файлы (read_file), прежде чем что-то менять.\n" +
            "2. Для редактирования существующих файлов предпочитай patch_file; для новых файлов используй write_file.\n" +
            "3. Работай последовательно до полного выполнения задачи, проверяй результат и в конце кратко отчитайся пользователю на русском языке, какие файлы были изменены."
    }
}
