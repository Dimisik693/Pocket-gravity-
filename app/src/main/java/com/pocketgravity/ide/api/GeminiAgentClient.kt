package com.pocketgravity.ide.api

import com.pocketgravity.ide.model.ApiKeyTier
import com.pocketgravity.ide.model.GeminiModelOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

data class GeminiFunctionCall(
    val name: String,
    val args: JSONObject
)

data class GeminiTurnResult(
    val text: String?,
    val thoughts: String?,
    val functionCalls: List<GeminiFunctionCall>,
    val rawModelContent: JSONObject
)

data class ModelCatalogCheckResult(
    val tier: ApiKeyTier,
    val availableModels: List<GeminiModelOption>,
    val statusMessage: String
)

class GeminiAgentClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    val curatedCatalog: List<GeminiModelOption> = listOf(
        GeminiModelOption("gemini-4-hydrogen", "Gemini 4 Hydrogen", false, "Быстрая агентная модель (Free + Paid)"),
        GeminiModelOption("gemini-3.5-flash-lite", "Gemini 3.5 Flash-Lite", false, "Сверхбыстрая лёгкая модель (Free + Paid)"),
        GeminiModelOption("gemini-2.5-flash", "Gemini 2.5 Flash", false, "Сбалансированная модель (Free + Paid)"),
        GeminiModelOption("gemini-2.5-flash-lite", "Gemini 2.5 Flash-Lite", false, "Экономичная модель (Free + Paid)"),
        GeminiModelOption("gemini-4-neon", "Gemini 4 Neon", true, "Продвинутый кодинг и агенты (Paid)"),
        GeminiModelOption("gemini-4-carbon", "Gemini 4 Carbon", true, "Флагман для сложной архитектуры (Paid)"),
        GeminiModelOption("gemini-2.5-pro", "Gemini 2.5 Pro", true, "Глубокое рассуждение (Paid)")
    )

    suspend fun detectTierAndModels(apiKey: String): Result<ModelCatalogCheckResult> = withContext(Dispatchers.IO) {
        runCatching {
            require(apiKey.isNotBlank()) { "Введите Gemini API Key" }
            val key = apiKey.trim()

            // 1. Fetch live model list from Google AI
            val modelsReq = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models?key=$key")
                .get()
                .build()
            val modelsResp = client.newCall(modelsReq).execute()
            val modelsBody = modelsResp.body?.string().orEmpty()
            if (!modelsResp.isSuccessful) {
                error("Неверный ключ или ошибка API (${modelsResp.code}): $modelsBody")
            }

            val remoteIds = mutableSetOf<String>()
            val modelsArr = JSONObject(modelsBody).optJSONArray("models") ?: JSONArray()
            for (i in 0 until modelsArr.length()) {
                val m = modelsArr.getJSONObject(i)
                val methods = m.optJSONArray("supportedGenerationMethods")?.toString().orEmpty()
                if (methods.contains("generateContent")) {
                    val id = m.optString("name").removePrefix("models/")
                    if (id.startsWith("gemini-")) remoteIds.add(id)
                }
            }

            // 2. Probe a Paid-only model (gemini-4-carbon) with minimal 1-token check
            val isPaid = probePaidTier(key)
            val tier = if (isPaid) ApiKeyTier.PAID else ApiKeyTier.FREE

            // 3. Build final model list: curated + any extra live models
            val knownIds = curatedCatalog.map { it.id }.toSet()
            val merged = curatedCatalog.filter { option ->
                val existsRemotely = remoteIds.isEmpty() || remoteIds.contains(option.id)
                val allowedByTier = !option.isPaidOnly || isPaid
                existsRemotely && allowedByTier
            }.toMutableList()

            if (isPaid) {
                remoteIds.filter { it !in knownIds && !it.contains("embedding") && !it.contains("live") }
                    .sorted()
                    .forEach { extraId ->
                        merged.add(GeminiModelOption(extraId, extraId, true, "Модель из Google AI API"))
                    }
            }

            val msg = if (isPaid) {
                "Платный тариф подтверждён: доступны все ${merged.size} моделей (Free + Paid)."
            } else {
                "Бесплатный тариф: показаны ${merged.size} бесплатных моделей Google AI."
            }

            ModelCatalogCheckResult(tier = tier, availableModels = merged, statusMessage = msg)
        }
    }

    private fun probePaidTier(apiKey: String): Boolean {
        return runCatching {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-4-carbon:generateContent?key=$apiKey"
            val body = JSONObject().apply {
                put("contents", JSONArray().put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().put("text", "ok")))
                }))
                put("generationConfig", JSONObject().put("maxOutputTokens", 1))
            }
            val req = Request.Builder()
                .url(url)
                .post(body.toString().toRequestBody(jsonMediaType))
                .build()
            client.newCall(req).execute().use { resp ->
                resp.isSuccessful
            }
        }.getOrDefault(false)
    }

    suspend fun streamNextStep(
        apiKey: String,
        modelName: String,
        contents: JSONArray,
        systemPrompt: String,
        includeTools: Boolean = true,
        includeThoughts: Boolean = true,
        onPartialText: (String) -> Unit = {},
        onPartialThoughts: (String) -> Unit = {}
    ): Result<GeminiTurnResult> = withContext(Dispatchers.IO) {
        runCatching {
            require(apiKey.isNotBlank()) { "Укажите Gemini API Key в настройках." }
            val cleanModel = modelName.trim()
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$cleanModel:streamGenerateContent?alt=sse&key=${apiKey.trim()}"

            val genConfig = JSONObject().apply {
                put("temperature", 0.25)
                if (includeThoughts) {
                    val tc = JSONObject().put("includeThoughts", true)
                    if (cleanModel.startsWith("gemini-4") || cleanModel.startsWith("gemini-3")) {
                        tc.put("thinkingLevel", "HIGH")
                    } else if (cleanModel.startsWith("gemini-2.5")) {
                        tc.put("thinkingBudget", 2048)
                    }
                    put("thinkingConfig", tc)
                }
            }

            val bodyJson = JSONObject().apply {
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
                })
                put("contents", contents)
                if (includeTools) {
                    put("tools", JSONArray().put(JSONObject().put("functionDeclarations", buildToolDeclarations())))
                }
                put("generationConfig", genConfig)
            }

            val request = Request.Builder()
                .url(url)
                .post(bodyJson.toString().toRequestBody(jsonMediaType))
                .build()

            val response = client.newCall(request).execute()
            if (!response.isSuccessful) {
                val errBody = response.body?.string().orEmpty()
                error("API ошибка ${response.code}: $errBody")
            }

            val bodyStream = response.body?.byteStream() ?: error("Пустой поток ответа")
            val accumulatedText = StringBuilder()
            val accumulatedThoughts = StringBuilder()
            val functionCalls = mutableListOf<GeminiFunctionCall>()
            val rawParts = JSONArray()

            BufferedReader(InputStreamReader(bodyStream, Charsets.UTF_8)).use { reader ->
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    val trimmed = line?.trim().orEmpty()
                    if (!trimmed.startsWith("data:")) continue
                    val jsonStr = trimmed.removePrefix("data:").trim()
                    if (jsonStr.isEmpty() || jsonStr == "[DONE]") continue

                    val chunk = runCatching { JSONObject(jsonStr) }.getOrNull() ?: continue
                    val candidates = chunk.optJSONArray("candidates") ?: continue
                    if (candidates.length() == 0) continue

                    val content = candidates.getJSONObject(0).optJSONObject("content") ?: continue
                    val parts = content.optJSONArray("parts") ?: continue

                    for (i in 0 until parts.length()) {
                        val part = parts.getJSONObject(i)
                        rawParts.put(part)

                        if (part.has("text")) {
                            val t = part.getString("text")
                            if (part.optBoolean("thought", false)) {
                                accumulatedThoughts.append(t)
                                onPartialThoughts(accumulatedThoughts.toString())
                            } else {
                                accumulatedText.append(t)
                                onPartialText(accumulatedText.toString())
                            }
                        }
                        if (part.has("functionCall")) {
                            val fc = part.getJSONObject("functionCall")
                            functionCalls.add(
                                GeminiFunctionCall(
                                    name = fc.getString("name"),
                                    args = fc.optJSONObject("args") ?: JSONObject()
                                )
                            )
                        }
                    }
                }
            }

            val rawModelContent = JSONObject().apply {
                put("role", "model")
                put("parts", rawParts)
            }

            GeminiTurnResult(
                text = accumulatedText.toString().takeIf { it.isNotBlank() },
                thoughts = accumulatedThoughts.toString().takeIf { it.isNotBlank() },
                functionCalls = functionCalls,
                rawModelContent = rawModelContent
            )
        }
    }

    private fun buildToolDeclarations(): JSONArray = JSONArray().apply {
        put(tool("list_files", "Показать файлы и папки в рабочей директории проекта.", mapOf(
            "path" to prop("string", "Отнотельный путь к папке (пусто для корня)."),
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
}
