package com.pocketgravity.ide.api

import com.pocketgravity.ide.model.ApiKeyTier
import com.pocketgravity.ide.model.AttachmentKind
import com.pocketgravity.ide.model.ChatAttachment
import com.pocketgravity.ide.model.LlmProvider
import com.pocketgravity.ide.model.ModelOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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

data class AgentToolCall(
    val id: String,
    val name: String,
    val args: JSONObject
)

data class LlmTurnResult(
    val text: String?,
    val thoughts: String?,
    val toolCalls: List<AgentToolCall>,
    val rawAssistantMessage: JSONObject
)

data class ProviderDetectionResult(
    val provider: LlmProvider,
    val tier: ApiKeyTier,
    val models: List<ModelOption>,
    val statusMessage: String
)

class UniversalLlmClient {

    var onRequestMade: (() -> Unit)? = null

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    val geminiCurated: List<ModelOption> = listOf(
        ModelOption("gemini-4-hydrogen", "Gemini 4 Hydrogen", LlmProvider.GEMINI, false, "Быстрая агентная модель (Free + Paid)"),
        ModelOption("gemini-3.5-flash-lite", "Gemini 3.5 Flash-Lite", LlmProvider.GEMINI, false, "Сверхбыстрая модель (Free + Paid)"),
        ModelOption("gemini-2.5-flash", "Gemini 2.5 Flash", LlmProvider.GEMINI, false, "Сбалансированная модель (Free + Paid)"),
        ModelOption("gemini-2.5-flash-lite", "Gemini 2.5 Flash-Lite", LlmProvider.GEMINI, false, "Экономичная модель (Free + Paid)"),
        ModelOption("gemini-4-neon", "Gemini 4 Neon", LlmProvider.GEMINI, true, "Продвинутый кодинг и агенты (Paid)"),
        ModelOption("gemini-4-carbon", "Gemini 4 Carbon", LlmProvider.GEMINI, true, "Флагман архитектуры (Paid)"),
        ModelOption("gemini-2.5-pro", "Gemini 2.5 Pro", LlmProvider.GEMINI, true, "Глубокое рассуждение (Paid)")
    )

    suspend fun detectProviderAndModels(
        apiKey: String,
        customBaseUrl: String = ""
    ): Result<ProviderDetectionResult> = withContext(Dispatchers.IO) {
        runCatching {
            val key = apiKey.trim()
            if (key.isBlank() && customBaseUrl.isBlank()) {
                return@runCatching detectOpenCodeFreeModels()
            }

            if (customBaseUrl.isNotBlank()) {
                val models = fetchOpenAiCompatibleModels(customBaseUrl.trim().trimEnd('/'), key, LlmProvider.CUSTOM)
                return@runCatching ProviderDetectionResult(
                    provider = LlmProvider.CUSTOM,
                    tier = ApiKeyTier.PAID,
                    models = models,
                    statusMessage = "Custom API: найдено ${models.size} моделей."
                )
            }

            val guessedProvider = when {
                key.startsWith("nvapi-") -> LlmProvider.NVIDIA
                key.startsWith("AIza") -> LlmProvider.GEMINI
                key.startsWith("sk-ant-") -> LlmProvider.ANTHROPIC
                key.startsWith("gsk_") -> LlmProvider.GROQ
                key.startsWith("sk-or-v1-") || key.startsWith("sk-or-") -> LlmProvider.OPENROUTER
                key.startsWith("xai-") -> LlmProvider.XAI
                key.startsWith("arena") -> LlmProvider.ARENA
                else -> detectOpenAiOrDeepSeek(key)
            }

            when (guessedProvider) {
                LlmProvider.ARENA -> {
                    val fetched = runCatching {
                        fetchOpenAiCompatibleModels("https://api.arena.ai/v1", key, LlmProvider.ARENA)
                    }.getOrDefault(emptyList())
                    val hasAuto = fetched.any { it.id == "arena-auto" }
                    val models = if (hasAuto) {
                        fetched
                    } else {
                        listOf(
                            ModelOption("arena-auto", "Arena Auto", LlmProvider.ARENA, false, "Умный роутер Arena AI для кода")
                        ) + fetched
                    }
                    ProviderDetectionResult(LlmProvider.ARENA, ApiKeyTier.FREE, models, "Сервис: Arena AI • моделей: ${models.size}")
                }
                LlmProvider.NVIDIA -> {
                    val models = fetchOpenAiCompatibleModels("https://integrate.api.nvidia.com/v1", key, LlmProvider.NVIDIA)
                    ProviderDetectionResult(LlmProvider.NVIDIA, ApiKeyTier.FREE, models, "Сервис: NVIDIA NIM • моделей: ${models.size}")
                }
                LlmProvider.GEMINI -> detectGeminiModels(key)
                LlmProvider.ANTHROPIC -> detectAnthropicModels(key)
                LlmProvider.GROQ -> {
                    val models = fetchOpenAiCompatibleModels("https://api.groq.com/openai/v1", key, LlmProvider.GROQ)
                    ProviderDetectionResult(LlmProvider.GROQ, ApiKeyTier.FREE, models, "Сервис: Groq • моделей: ${models.size}")
                }
                LlmProvider.OPENROUTER -> {
                    val models = fetchOpenAiCompatibleModels("https://openrouter.ai/api/v1", key, LlmProvider.OPENROUTER)
                    ProviderDetectionResult(LlmProvider.OPENROUTER, ApiKeyTier.PAID, models, "Сервис: OpenRouter • моделей: ${models.size}")
                }
                LlmProvider.XAI -> {
                    val models = fetchOpenAiCompatibleModels("https://api.x.ai/v1", key, LlmProvider.XAI)
                    ProviderDetectionResult(LlmProvider.XAI, ApiKeyTier.PAID, models, "Сервис: xAI (Grok) • моделей: ${models.size}")
                }
                LlmProvider.DEEPSEEK -> {
                    val models = fetchOpenAiCompatibleModels("https://api.deepseek.com/v1", key, LlmProvider.DEEPSEEK)
                    ProviderDetectionResult(LlmProvider.DEEPSEEK, ApiKeyTier.PAID, models, "Сервис: DeepSeek • моделей: ${models.size}")
                }
                else -> {
                    val models = fetchOpenAiCompatibleModels("https://api.openai.com/v1", key, LlmProvider.OPENAI)
                    ProviderDetectionResult(LlmProvider.OPENAI, ApiKeyTier.PAID, models, "Сервис: OpenAI • моделей: ${models.size}")
                }
            }
        }
    }

    private fun detectOpenCodeFreeModels(): ProviderDetectionResult {
        val curated = listOf(
            ModelOption("big-pickle", "Big Pickle (Free)", LlmProvider.OPENCODE_FREE, false, "OpenCode Zen Free (без ключа)"),
            ModelOption("mimo-v2-pro-free", "MiMo V2 Pro Free", LlmProvider.OPENCODE_FREE, false, "OpenCode Zen Free (Xiaomi Coding)"),
            ModelOption("mimo-v2-omni-free", "MiMo V2 Omni Free", LlmProvider.OPENCODE_FREE, false, "OpenCode Zen Free (Multimodal)"),
            ModelOption("minimax-m2.5-free", "MiniMax M2.5 Free", LlmProvider.OPENCODE_FREE, false, "OpenCode Zen Free (Coding)"),
            ModelOption("nemotron-3-super-free", "Nemotron 3 Super Free", LlmProvider.OPENCODE_FREE, false, "OpenCode Zen Free (NVIDIA)"),
            ModelOption("nemotron-3.5-lightning-free", "Nemotron 3.5 Lightning Free", LlmProvider.OPENCODE_FREE, false, "OpenCode Zen Free"),
            ModelOption("hy3-free", "HY3 Free", LlmProvider.OPENCODE_FREE, false, "OpenCode Zen Free"),
            ModelOption("laguna-s-2.1-free", "Laguna S 2.1 Free", LlmProvider.OPENCODE_FREE, false, "OpenCode Zen Free")
        )
        val live = runCatching {
            val req = Request.Builder()
                .url("https://opencode.ai/zen/v1/models")
                .header("User-Agent", "opencode/latest/2.4.4/cli")
                .header("x-opencode-client", "cli")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("data") ?: JSONArray()
                val out = mutableListOf<ModelOption>()
                for (i in 0 until arr.length()) {
                    val id = arr.getJSONObject(i).optString("id")
                    if (id.endsWith("-free") || id == "big-pickle") {
                        out.add(ModelOption(id, id, LlmProvider.OPENCODE_FREE, false, "OpenCode Zen Free (live)"))
                    }
                }
                out
            }
        }.getOrDefault(emptyList())

        val finalModels = if (live.isNotEmpty()) live else curated
        return ProviderDetectionResult(
            provider = LlmProvider.OPENCODE_FREE,
            tier = ApiKeyTier.FREE,
            models = finalModels,
            statusMessage = "OpenCode Free (без ключа): ${finalModels.size} моделей (если сервер вернёт 403 — укажите бесплатный ключ Google AI / Groq)"
        )
    }

    private fun detectOpenAiOrDeepSeek(key: String): LlmProvider {
        val openAiOk = runCatching {
            val req = Request.Builder()
                .url("https://api.openai.com/v1/models")
                .header("Authorization", "Bearer $key")
                .get()
                .build()
            client.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
        if (openAiOk) return LlmProvider.OPENAI

        val deepSeekOk = runCatching {
            val req = Request.Builder()
                .url("https://api.deepseek.com/v1/models")
                .header("Authorization", "Bearer $key")
                .get()
                .build()
            client.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
        if (deepSeekOk) return LlmProvider.DEEPSEEK

        val arenaOk = runCatching {
            val req = Request.Builder()
                .url("https://api.arena.ai/v1/models")
                .header("Authorization", "Bearer $key")
                .get()
                .build()
            client.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
        return if (arenaOk) LlmProvider.ARENA else LlmProvider.OPENAI
    }

    private fun detectGeminiModels(key: String): ProviderDetectionResult {
        val req = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models?key=$key")
            .get()
            .build()
        val resp = client.newCall(req).execute()
        val body = resp.body?.string().orEmpty()
        if (!resp.isSuccessful) {
            error("Ошибка Google AI (${resp.code}): $body")
        }

        val remoteIds = mutableSetOf<String>()
        val arr = JSONObject(body).optJSONArray("models") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val m = arr.getJSONObject(i)
            val methods = m.optJSONArray("supportedGenerationMethods")?.toString().orEmpty()
            if (methods.contains("generateContent")) {
                val id = m.optString("name").removePrefix("models/")
                if (id.startsWith("gemini-")) remoteIds.add(id)
            }
        }

        val knownIds = geminiCurated.map { it.id }.toSet()
        val merged = geminiCurated.filter { opt ->
            remoteIds.isEmpty() || remoteIds.contains(opt.id)
        }.toMutableList()

        remoteIds.filter { it !in knownIds && !it.contains("embedding") && !it.contains("live") && !it.contains("aqa") && !it.contains("imagen") }
            .sorted()
            .forEach { extra ->
                merged.add(ModelOption(extra, extra, LlmProvider.GEMINI, false, "Google AI Studio"))
            }

        val tier = ApiKeyTier.FREE
        val msg = "Сервис: Google AI • Найдено ${merged.size} моделей (квота не тратится при проверке)" 
        return ProviderDetectionResult(LlmProvider.GEMINI, tier, merged, msg)
    }

    private fun detectAnthropicModels(key: String): ProviderDetectionResult {
        val req = Request.Builder()
            .url("https://api.anthropic.com/v1/models")
            .header("x-api-key", key)
            .header("anthropic-version", "2023-06-01")
            .get()
            .build()
        val models = runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("data") ?: JSONArray()
                (0 until arr.length()).map { i ->
                    val obj = arr.getJSONObject(i)
                    val id = obj.getString("id")
                    ModelOption(id, obj.optString("display_name", id), LlmProvider.ANTHROPIC, true, "Anthropic Claude")
                }
            }
        }.getOrElse {
            listOf(
                ModelOption("claude-sonnet-4-20250514", "Claude Sonnet 4", LlmProvider.ANTHROPIC, true, "Anthropic Claude"),
                ModelOption("claude-3-7-sonnet-20250219", "Claude 3.7 Sonnet", LlmProvider.ANTHROPIC, true, "Anthropic Claude")
            )
        }
        return ProviderDetectionResult(LlmProvider.ANTHROPIC, ApiKeyTier.PAID, models, "Сервис: Anthropic • моделей: ${models.size}")
    }

    private fun fetchOpenAiCompatibleModels(
        baseUrl: String,
        key: String,
        provider: LlmProvider
    ): List<ModelOption> {
        val reqBuilder = Request.Builder().url("$baseUrl/models").get()
        if (key.isNotBlank()) reqBuilder.header("Authorization", "Bearer $key")
        val resp = client.newCall(reqBuilder.build()).execute()
        val body = resp.body?.string().orEmpty()
        if (!resp.isSuccessful) {
            error("Ошибка ${provider.displayName} (${resp.code}): $body")
        }
        val arr = JSONObject(body).optJSONArray("data") ?: JSONArray()
        val skipWords = listOf("whisper", "tts", "embed", "rerank", "dall-e", "flux", "sdxl", "stable-diffusion", "parse", "deplot", "fuyu", "kosmos", "alphafold", "boltz", "esmfold", "diffdock", "fourcastnet", "weather", "audio", "realtime", "transcribe", "sora", "moderation", "babbage", "davinci", "image-gen", "imagen")
        val list = mutableListOf<ModelOption>()
        for (i in 0 until arr.length()) {
            val id = arr.getJSONObject(i).optString("id")
            val lower = id.lowercase()
            if (id.isNotBlank() && skipWords.none { lower.contains(it) }) {
                list.add(ModelOption(id, id, provider, provider != LlmProvider.GROQ && provider != LlmProvider.NVIDIA && id != "arena-auto", provider.displayName))
            }
        }
        val preferred = listOf(
            "arena-auto",
            "gpt-4.1", "gpt-4o", "gpt-4o-mini", "o4-mini",
            "deepseek-chat", "deepseek-reasoner",
            "llama-3.3-70b-versatile", "openai/gpt-oss-120b",
            "openai/gpt-4o-mini", "google/gemini-2.5-flash", "anthropic/claude-sonnet-4",
            "grok-3", "grok-3-mini",
            "meta/llama-3.3-70b-instruct",
            "qwen/qwen2.5-coder-32b-instruct",
            "nvidia/llama-3.1-nemotron-70b-instruct",
            "mistralai/mixtral-8x22b-instruct-v0.1"
        )
        return list.sortedWith(compareBy<ModelOption> { opt ->
            val idx = preferred.indexOf(opt.id)
            if (idx >= 0) idx else 100
        }.thenBy { it.id }).take(250)
    }

    suspend fun streamNextStepWithRetry(
        provider: LlmProvider,
        apiKey: String,
        customBaseUrl: String,
        modelName: String,
        conversation: JSONArray,
        systemPrompt: String,
        includeTools: Boolean = true,
        includeThoughts: Boolean = true,
        onStatusText: (String) -> Unit = {},
        onPartialText: (String) -> Unit = {},
        onPartialThoughts: (String) -> Unit = {}
    ): Result<LlmTurnResult> = withContext(Dispatchers.IO) {
        var attempt = 0
        while (attempt < 2) {
            attempt++
            onRequestMade?.invoke()
            val result = when (provider) {
                LlmProvider.GEMINI -> streamGemini(
                    apiKey, modelName, conversation, systemPrompt,
                    includeTools, includeThoughts, onPartialText, onPartialThoughts
                )
                LlmProvider.ANTHROPIC -> callAnthropic(
                    apiKey, modelName, conversation, systemPrompt, includeTools
                )
                else -> streamOpenAiCompatible(
                    provider, apiKey, customBaseUrl, modelName, conversation,
                    systemPrompt, includeTools, onPartialText, onPartialThoughts
                )
            }

            if (result.isSuccess) return@withContext result

            val errMsg = result.exceptionOrNull()?.message.orEmpty()
            val isHttp429 = errMsg.startsWith("API ошибка 429") || errMsg.startsWith("Anthropic ошибка 429")
            if (isHttp429) {
                val lower = errMsg.lowercase()
                val q = '"'
                val isHardBlock = lower.contains("${q}limit${q}: 0") ||
                    lower.contains("${q}limit${q}:0") ||
                    lower.contains("freeusagelimiterror") ||
                    lower.contains("insufficient_quota")
                if (isHardBlock) {
                    return@withContext Result.failure(
                        IllegalStateException("Лимит/баланс API (429): ${errMsg.take(320)}")
                    )
                }
                if (attempt < 2) {
                    val waitSec = parseRetrySeconds(errMsg).coerceIn(3, 15)
                    for (sec in waitSec downTo 1) {
                        onStatusText("Лимит API (429): жду $sec сек...")
                        delay(1000L)
                    }
                    onStatusText("Повторный запрос...")
                    continue
                }
            }
            return@withContext result
        }
        Result.failure(IllegalStateException("Лимит API (429): сервер отклонил повторный запрос. Подождите или смените модель."))
    }

    private fun parseRetrySeconds(errorText: String): Int {
        val regex = Regex("(?:retry in|retry after|retryDelay)[^0-9]*([0-9]+(?:[.][0-9]+)?)", RegexOption.IGNORE_CASE)
        val match = regex.find(errorText)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
        val seconds = match?.let { kotlin.math.ceil(it).toInt() + 1 } ?: 20
        return seconds.coerceIn(3, 90)
    }

    private fun streamGemini(
        apiKey: String,
        modelName: String,
        contents: JSONArray,
        systemPrompt: String,
        includeTools: Boolean,
        includeThoughts: Boolean,
        onPartialText: (String) -> Unit,
        onPartialThoughts: (String) -> Unit
    ): Result<LlmTurnResult> = runCatching {
        require(apiKey.isNotBlank()) { "Укажите API Key в настройках." }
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
                put("tools", JSONArray().put(JSONObject().put("functionDeclarations", buildGeminiTools())))
            }
            put("generationConfig", genConfig)
        }

        val req = Request.Builder()
            .url(url)
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
            .build()

        val resp = client.newCall(req).execute()
        if (!resp.isSuccessful) {
            val errBody = resp.body?.string().orEmpty()
            val retryHdr = resp.header("Retry-After")?.let { "Retry after ${it}s. " }.orEmpty()
            error("API ошибка ${resp.code}: $retryHdr$errBody")
        }

        val stream = resp.body?.byteStream() ?: error("Пустой ответ")
        val accText = StringBuilder()
        val accThoughts = StringBuilder()
        val calls = mutableListOf<AgentToolCall>()
        val rawParts = JSONArray()

        BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                val tLine = line?.trim().orEmpty()
                if (!tLine.startsWith("data:")) continue
                val payload = tLine.removePrefix("data:").trim()
                if (payload.isEmpty() || payload == "[DONE]") continue

                val chunk = runCatching { JSONObject(payload) }.getOrNull() ?: continue
                val candidates = chunk.optJSONArray("candidates") ?: continue
                if (candidates.length() == 0) continue
                val content = candidates.getJSONObject(0).optJSONObject("content") ?: continue
                val parts = content.optJSONArray("parts") ?: continue

                for (i in 0 until parts.length()) {
                    val part = parts.getJSONObject(i)
                    rawParts.put(part)
                    if (part.has("text")) {
                        val txt = part.getString("text")
                        if (part.optBoolean("thought", false)) {
                            accThoughts.append(txt)
                            onPartialThoughts(accThoughts.toString())
                        } else {
                            accText.append(txt)
                            onPartialText(accText.toString())
                        }
                    }
                    if (part.has("functionCall")) {
                        val fc = part.getJSONObject("functionCall")
                        calls.add(
                            AgentToolCall(
                                id = fc.getString("name") + "_" + calls.size,
                                name = fc.getString("name"),
                                args = fc.optJSONObject("args") ?: JSONObject()
                            )
                        )
                    }
                }
            }
        }

        LlmTurnResult(
            text = accText.toString().takeIf { it.isNotBlank() },
            thoughts = accThoughts.toString().takeIf { it.isNotBlank() },
            toolCalls = calls,
            rawAssistantMessage = JSONObject().put("role", "model").put("parts", rawParts)
        )
    }

    private fun streamOpenAiCompatible(
        provider: LlmProvider,
        apiKey: String,
        customBaseUrl: String,
        modelName: String,
        messages: JSONArray,
        systemPrompt: String,
        includeTools: Boolean,
        onPartialText: (String) -> Unit,
        onPartialThoughts: (String) -> Unit
    ): Result<LlmTurnResult> = runCatching {
        val baseUrl = when (provider) {
            LlmProvider.OPENCODE_FREE -> "https://opencode.ai/zen/v1"
            LlmProvider.ARENA -> "https://api.arena.ai/v1"
            LlmProvider.NVIDIA -> "https://integrate.api.nvidia.com/v1"
            LlmProvider.GROQ -> "https://api.groq.com/openai/v1"
            LlmProvider.OPENROUTER -> "https://openrouter.ai/api/v1"
            LlmProvider.DEEPSEEK -> "https://api.deepseek.com/v1"
            LlmProvider.XAI -> "https://api.x.ai/v1"
            LlmProvider.CUSTOM -> customBaseUrl.trim().trimEnd('/')
            else -> "https://api.openai.com/v1"
        }

        val fullMessages = JSONArray().apply {
            put(JSONObject().put("role", "system").put("content", systemPrompt))
            for (i in 0 until messages.length()) put(messages.get(i))
        }

        val bodyJson = JSONObject().apply {
            put("model", modelName.trim())
            put("messages", fullMessages)
            put("stream", true)
            put("temperature", 0.25)
            if (includeTools) {
                put("tools", buildOpenAiTools())
            }
        }

        val reqBuilder = Request.Builder()
            .url("$baseUrl/chat/completions")
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
        if (provider == LlmProvider.OPENCODE_FREE) {
            reqBuilder.header("User-Agent", "opencode/latest/2.4.4/cli")
            reqBuilder.header("x-opencode-client", "cli")
        } else if (apiKey.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer ${apiKey.trim()}")
        }

        var resp = client.newCall(reqBuilder.build()).execute()
        if (!resp.isSuccessful && provider == LlmProvider.OPENCODE_FREE && (resp.code == 403 || resp.code == 401 || resp.code == 404)) {
            resp.close()
            val fallbackReq = Request.Builder()
                .url("https://opencode.ai/inference/openai/v1/chat/completions")
                .post(bodyJson.toString().toRequestBody(jsonMediaType))
                .header("User-Agent", "opencode/latest/2.4.4/cli")
                .header("x-opencode-client", "cli")
                .build()
            resp = client.newCall(fallbackReq).execute()
        }
        if (!resp.isSuccessful) {
            val errBody = resp.body?.string().orEmpty()
            val retryHdr = resp.header("Retry-After")?.let { "Retry after ${it}s. " }.orEmpty()
            if ((resp.code == 403 || resp.code == 401 || resp.code == 404) && provider == LlmProvider.OPENCODE_FREE) {
                error("OpenCode Free недоступен напрямую с телефона (сервер требует клиент OpenCode CLI: $errBody). Получите бесплатный ключ без карты в Google AI Studio (AIza...) или Groq (gsk_...) и вставьте в Настройках, либо запустите npx zen-proxy в Termux (http://127.0.0.1:8787/v1).")
            }
            if (resp.code == 404 && provider == LlmProvider.NVIDIA) {
                error("NVIDIA 404 (модель '$modelName' не найдена или у аккаунта на build.nvidia.com не включены Public API Endpoints). Попробуйте выбрать в Настройках другую модель или проверьте права ключа на build.nvidia.com.")
            }
            error("API ошибка ${resp.code}: $retryHdr$errBody")
        }

        val stream = resp.body?.byteStream() ?: error("Пустой поток")
        val accText = StringBuilder()
        val accThoughts = StringBuilder()
        val toolAcc = linkedMapOf<Int, Triple<String, String, StringBuilder>>()

        BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                val tLine = line?.trim().orEmpty()
                if (!tLine.startsWith("data:")) continue
                val payload = tLine.removePrefix("data:").trim()
                if (payload.isEmpty() || payload == "[DONE]") continue

                val chunk = runCatching { JSONObject(payload) }.getOrNull() ?: continue
                val choices = chunk.optJSONArray("choices") ?: continue
                if (choices.length() == 0) continue
                val delta = choices.getJSONObject(0).optJSONObject("delta") ?: continue

                if (delta.has("reasoning_content") && !delta.isNull("reasoning_content")) {
                    accThoughts.append(delta.getString("reasoning_content"))
                    onPartialThoughts(accThoughts.toString())
                }
                if (delta.has("content") && !delta.isNull("content")) {
                    accText.append(delta.getString("content"))
                    onPartialText(accText.toString())
                }
                if (delta.has("tool_calls")) {
                    val tcArr = delta.getJSONArray("tool_calls")
                    for (i in 0 until tcArr.length()) {
                        val tc = tcArr.getJSONObject(i)
                        val idx = tc.optInt("index", 0)
                        val existing = toolAcc[idx]
                        val id = tc.optString("id").ifBlank { existing?.first ?: "call_$idx" }
                        val fn = tc.optJSONObject("function")
                        val name = fn?.optString("name").orEmpty().ifBlank { existing?.second.orEmpty() }
                        val argsChunk = fn?.optString("arguments").orEmpty()
                        val sb = existing?.third ?: StringBuilder()
                        sb.append(argsChunk)
                        toolAcc[idx] = Triple(id, name, sb)
                    }
                }
            }
        }

        val calls = toolAcc.values.map { (id, name, argsSb) ->
            val argsJson = runCatching { JSONObject(argsSb.toString()) }.getOrDefault(JSONObject())
            AgentToolCall(id = id, name = name, args = argsJson)
        }

        val assistantMsg = JSONObject().apply {
            put("role", "assistant")
            put("content", accText.toString().ifBlank { JSONObject.NULL })
            if (calls.isNotEmpty()) {
                put("tool_calls", JSONArray().apply {
                    calls.forEach { c ->
                        put(JSONObject().apply {
                            put("id", c.id)
                            put("type", "function")
                            put("function", JSONObject().put("name", c.name).put("arguments", c.args.toString()))
                        })
                    }
                })
            }
        }

        LlmTurnResult(
            text = accText.toString().takeIf { it.isNotBlank() },
            thoughts = accThoughts.toString().takeIf { it.isNotBlank() },
            toolCalls = calls,
            rawAssistantMessage = assistantMsg
        )
    }

    private fun callAnthropic(
        apiKey: String,
        modelName: String,
        messages: JSONArray,
        systemPrompt: String,
        includeTools: Boolean
    ): Result<LlmTurnResult> = runCatching {
        val bodyJson = JSONObject().apply {
            put("model", modelName.trim())
            put("max_tokens", 4096)
            put("system", systemPrompt)
            put("messages", messages)
            if (includeTools) {
                put("tools", buildAnthropicTools())
            }
        }
        val req = Request.Builder()
            .url("https://api.anthropic.com/v1/messages")
            .header("x-api-key", apiKey.trim())
            .header("anthropic-version", "2023-06-01")
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
            .build()

        val resp = client.newCall(req).execute()
        val bodyStr = resp.body?.string().orEmpty()
        if (!resp.isSuccessful) {
            val retryHdr = resp.header("Retry-After")?.let { "Retry after ${it}s. " }.orEmpty()
            error("Anthropic ошибка ${resp.code}: $retryHdr$bodyStr")
        }

        val root = JSONObject(bodyStr)
        val contentArr = root.optJSONArray("content") ?: JSONArray()
        val textSb = StringBuilder()
        val thoughtsSb = StringBuilder()
        val calls = mutableListOf<AgentToolCall>()

        for (i in 0 until contentArr.length()) {
            val block = contentArr.getJSONObject(i)
            when (block.optString("type")) {
                "thinking" -> thoughtsSb.appendLine(block.optString("thinking"))
                "text" -> textSb.append(block.optString("text"))
                "tool_use" -> calls.add(
                    AgentToolCall(
                        id = block.getString("id"),
                        name = block.getString("name"),
                        args = block.optJSONObject("input") ?: JSONObject()
                    )
                )
            }
        }

        LlmTurnResult(
            text = textSb.toString().takeIf { it.isNotBlank() },
            thoughts = thoughtsSb.toString().takeIf { it.isNotBlank() },
            toolCalls = calls,
            rawAssistantMessage = JSONObject().put("role", "assistant").put("content", contentArr)
        )
    }

    fun buildUserMessage(
        provider: LlmProvider,
        text: String,
        attachments: List<ChatAttachment> = emptyList()
    ): JSONObject {
        val fullText = buildString {
            append(text)
            attachments.filter { it.kind == AttachmentKind.FILE && !it.textContent.isNullOrBlank() }.forEach { att ->
                append("\n\n[Прикреплённый файл: ${att.name}]\n${att.textContent}")
            }
        }

        return when (provider) {
            LlmProvider.GEMINI -> JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().apply {
                    put(JSONObject().put("text", fullText))
                    attachments.filter { (it.kind == AttachmentKind.IMAGE || it.kind == AttachmentKind.VIDEO) && it.base64Data != null }.forEach { att ->
                        put(JSONObject().put("inlineData", JSONObject().apply {
                            put("mimeType", att.mimeType)
                            put("data", att.base64Data)
                        }))
                    }
                })
            }
            LlmProvider.ANTHROPIC -> JSONObject().apply {
                put("role", "user")
                put("content", JSONArray().apply {
                    attachments.filter { it.kind == AttachmentKind.IMAGE && it.base64Data != null }.forEach { att ->
                        put(JSONObject().apply {
                            put("type", "image")
                            put("source", JSONObject().apply {
                                put("type", "base64")
                                put("media_type", att.mimeType)
                                put("data", att.base64Data)
                            })
                        })
                    }
                    put(JSONObject().put("type", "text").put("text", fullText))
                })
            }
            else -> {
                val images = attachments.filter { it.kind == AttachmentKind.IMAGE && it.base64Data != null }
                if (images.isEmpty()) {
                    JSONObject().put("role", "user").put("content", fullText)
                } else {
                    JSONObject().apply {
                        put("role", "user")
                        put("content", JSONArray().apply {
                            put(JSONObject().put("type", "text").put("text", fullText))
                            images.forEach { att ->
                                put(JSONObject().apply {
                                    put("type", "image_url")
                                    put("image_url", JSONObject().put("url", "data:${att.mimeType};base64,${att.base64Data}"))
                                })
                            }
                        })
                    }
                }
            }
        }
    }

    fun appendToolResults(
        provider: LlmProvider,
        conversation: JSONArray,
        results: List<Pair<AgentToolCall, String>>
    ) {
        when (provider) {
            LlmProvider.GEMINI -> {
                val parts = JSONArray()
                results.forEach { (call, out) ->
                    parts.put(JSONObject().put("functionResponse", JSONObject().apply {
                        put("name", call.name)
                        put("response", JSONObject().put("result", out))
                    }))
                }
                conversation.put(JSONObject().put("role", "user").put("parts", parts))
            }
            LlmProvider.ANTHROPIC -> {
                val content = JSONArray()
                results.forEach { (call, out) ->
                    content.put(JSONObject().apply {
                        put("type", "tool_result")
                        put("tool_use_id", call.id)
                        put("content", out)
                    })
                }
                conversation.put(JSONObject().put("role", "user").put("content", content))
            }
            else -> {
                results.forEach { (call, out) ->
                    conversation.put(JSONObject().apply {
                        put("role", "tool")
                        put("tool_call_id", call.id)
                        put("content", out)
                    })
                }
            }
        }
    }

    private fun toolSpecs(): List<Triple<String, String, Pair<Map<String, JSONObject>, List<String>>>> = listOf(
        Triple("list_files", "Показать файлы и папки (для доп. папок укажите @имя_папки/).",
            mapOf("path" to prop("string", "Относительный путь."), "recursive" to prop("boolean", "Рекурсивно")) to emptyList()),
        Triple("read_file", "Прочитать содержимое текстового файла.",
            mapOf("path" to prop("string", "Путь к файлу.")) to listOf("path")),
        Triple("write_file", "Создать или перезаписать файл.",
            mapOf("path" to prop("string", "Путь к файлу."), "content" to prop("string", "Содержимое.")) to listOf("path", "content")),
        Triple("patch_file", "Заменить точный фрагмент текста в файле.",
            mapOf("path" to prop("string", "Путь."), "target_text" to prop("string", "Старый текст."), "replacement_text" to prop("string", "Новый текст.")) to listOf("path", "target_text", "replacement_text")),
        Triple("delete_file", "Удалить файл или папку.",
            mapOf("path" to prop("string", "Путь.")) to listOf("path")),
        Triple("search_in_files", "Поиск текста по всем файлам проекта.",
            mapOf("query" to prop("string", "Запрос.")) to listOf("query"))
    )

    private fun buildGeminiTools(): JSONArray = JSONArray().apply {
        toolSpecs().forEach { (name, desc, spec) ->
            put(JSONObject().apply {
                put("name", name)
                put("description", desc)
                put("parameters", JSONObject().apply {
                    put("type", "OBJECT")
                    put("properties", JSONObject().apply { spec.first.forEach { (k, v) -> put(k, v) } })
                    if (spec.second.isNotEmpty()) put("required", JSONArray(spec.second))
                })
            })
        }
    }

    private fun buildOpenAiTools(): JSONArray = JSONArray().apply {
        toolSpecs().forEach { (name, desc, spec) ->
            put(JSONObject().apply {
                put("type", "function")
                put("function", JSONObject().apply {
                    put("name", name)
                    put("description", desc)
                    put("parameters", JSONObject().apply {
                        put("type", "object")
                        put("properties", JSONObject().apply {
                            spec.first.forEach { (k, v) ->
                                put(k, JSONObject().put("type", v.getString("type").lowercase()).put("description", v.getString("description")))
                            }
                        })
                        if (spec.second.isNotEmpty()) put("required", JSONArray(spec.second))
                    })
                })
            })
        }
    }

    private fun buildAnthropicTools(): JSONArray = JSONArray().apply {
        toolSpecs().forEach { (name, desc, spec) ->
            put(JSONObject().apply {
                put("name", name)
                put("description", desc)
                put("input_schema", JSONObject().apply {
                    put("type", "object")
                    put("properties", JSONObject().apply {
                        spec.first.forEach { (k, v) ->
                            put(k, JSONObject().put("type", v.getString("type").lowercase()).put("description", v.getString("description")))
                        }
                    })
                    if (spec.second.isNotEmpty()) put("required", JSONArray(spec.second))
                })
            })
        }
    }

    private fun prop(type: String, description: String): JSONObject = JSONObject().apply {
        put("type", type.uppercase())
        put("description", description)
    }
}
