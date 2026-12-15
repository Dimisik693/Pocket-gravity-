package com.pocketgravity.ide.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pocketgravity.ide.agent.AgentOrchestrator
import com.pocketgravity.ide.api.UniversalLlmClient
import com.pocketgravity.ide.files.SafFileManager
import com.pocketgravity.ide.jdk.JdkManager
import com.pocketgravity.ide.model.ApiKeyTier
import com.pocketgravity.ide.model.AppSettings
import com.pocketgravity.ide.model.AttachmentKind
import com.pocketgravity.ide.model.ChatAttachment
import com.pocketgravity.ide.model.ChatMessage
import com.pocketgravity.ide.model.ChatSession
import com.pocketgravity.ide.model.ExtraFolder
import com.pocketgravity.ide.model.FileItem
import com.pocketgravity.ide.model.LlmProvider
import com.pocketgravity.ide.model.MessageRole
import com.pocketgravity.ide.model.ModelOption
import com.pocketgravity.ide.model.PendingApproval
import com.pocketgravity.ide.model.ApiProfile
import com.pocketgravity.ide.model.UsageStats
import com.pocketgravity.ide.storage.ApiProfilesStore
import com.pocketgravity.ide.storage.ChatHistoryStore
import com.pocketgravity.ide.storage.UsageTracker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class MainUiState(
    val sessions: List<ChatSession> = emptyList(),
    val activeSessionId: String = "",
    val messages: List<ChatMessage> = emptyList(),
    val attachments: List<ChatAttachment> = emptyList(),
    val folderUri: Uri? = null,
    val folderName: String = "Папка не выбрана",
    val extraFolders: List<ExtraFolder> = emptyList(),
    val files: List<FileItem> = emptyList(),
    val selectedFilePath: String? = null,
    val selectedFileContent: String? = null,
    val settings: AppSettings = AppSettings(),
    val availableModels: List<ModelOption> = emptyList(),
    val keyTier: ApiKeyTier = ApiKeyTier.UNKNOWN,
    val tierStatusMessage: String = "Вставьте API Key любого сервиса и нажмите «Проверить»",
    val isCheckingKey: Boolean = false,
    val isRunning: Boolean = false,
    val thinkingStatusText: String = "",
    val pendingApproval: PendingApproval? = null,
    val jdkStatusText: String = "",
    val fileEditorStatus: String = "",
    val webPreviewUrl: String? = null,
    val webConsoleLogs: List<String> = emptyList(),
    val usageStats: UsageStats = UsageStats(),
    val apiProfiles: List<ApiProfile> = emptyList(),
    val autoFallback429: Boolean = true,
    val isImportingRepo: Boolean = false,
    val needsCloudflareAccountId: Boolean = false,
    val needsCloudflareGatewayId: Boolean = false
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = application.getSharedPreferences("pocket_gravity_prefs_v5", Context.MODE_PRIVATE)
    private val fileManager = SafFileManager(application)
    private val llmClient = UniversalLlmClient()
    private val historyStore = ChatHistoryStore(application)
    private val profilesStore = ApiProfilesStore(application)
    private val usageTracker = UsageTracker(application)
    val jdkManager = JdkManager(fileManager)
    private val orchestrator = AgentOrchestrator(fileManager, llmClient)
    private var activeJob: Job? = null

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    init {
        llmClient.onRequestMade = {
            usageTracker.recordRequest()
            _uiState.update { it.copy(usageStats = usageTracker.getStats()) }
        }
        val savedUri = prefs.getString("folder_uri", null)?.let { Uri.parse(it) }
        val savedProvider = runCatching {
            LlmProvider.valueOf(prefs.getString("provider", LlmProvider.OPENCODE_FREE.name)!!)
        }.getOrDefault(LlmProvider.GEMINI)

        val settings = AppSettings(
            apiKey = prefs.getString("api_key", "").orEmpty(),
            provider = savedProvider,
            customBaseUrl = prefs.getString("custom_base_url", "").orEmpty(),
            cloudflareAccountId = prefs.getString("cloudflare_account_id", "").orEmpty(),
            cloudflareGatewayId = prefs.getString("cloudflare_gateway_id", "").orEmpty(),
            modelName = prefs.getString("model_name", "big-pickle") ?: "big-pickle",
            autoApproveWrites = prefs.getBoolean("auto_approve", true),
            showThoughts = prefs.getBoolean("show_thoughts", true),
            maxSteps = prefs.getInt("max_steps", 15),
            targetJdkVersion = prefs.getInt("target_jdk", 17)
        )

        val loadedSessions = historyStore.loadSessions()
        val initialSession = loadedSessions.firstOrNull() ?: ChatSession()
        val sessionsList = if (loadedSessions.isEmpty()) listOf(initialSession) else loadedSessions

        _uiState.update {
            it.copy(
                sessions = sessionsList,
                activeSessionId = initialSession.id,
                messages = initialSession.messages,
                settings = settings,
                folderUri = savedUri,
                availableModels = llmClient.geminiCurated.filter { m -> !m.isPaidOnly },
                usageStats = usageTracker.getStats(),
                apiProfiles = profilesStore.loadProfiles(),
                autoFallback429 = prefs.getBoolean("auto_fallback_429", true)
            )
        }
        if (savedUri != null) refreshFiles(savedUri)
        checkApiKeyAndLoadModels(
            apiKey = settings.apiKey,
            customBaseUrl = settings.customBaseUrl,
            preferredProvider = settings.provider,
            cloudflareAccountId = settings.cloudflareAccountId,
            cloudflareGatewayId = settings.cloudflareGatewayId
        )
    }

    fun startNewChat() {
        val newSession = ChatSession(title = "Новый чат")
        val updated = listOf(newSession) + _uiState.value.sessions
        _uiState.update {
            it.copy(
                sessions = updated,
                activeSessionId = newSession.id,
                messages = emptyList(),
                attachments = emptyList()
            )
        }
        historyStore.saveSessions(updated)
    }

    fun selectSession(sessionId: String) {
        val target = _uiState.value.sessions.firstOrNull { it.id == sessionId } ?: return
        _uiState.update {
            it.copy(activeSessionId = target.id, messages = target.messages, attachments = emptyList())
        }
    }

    fun deleteSession(sessionId: String) {
        val remaining = _uiState.value.sessions.filterNot { it.id == sessionId }
        val nextList = if (remaining.isEmpty()) listOf(ChatSession()) else remaining
        val nextActive = if (_uiState.value.activeSessionId == sessionId) nextList.first() else nextList.firstOrNull { it.id == _uiState.value.activeSessionId } ?: nextList.first()
        _uiState.update {
            it.copy(sessions = nextList, activeSessionId = nextActive.id, messages = nextActive.messages)
        }
        historyStore.saveSessions(nextList)
    }

    fun checkApiKeyAndLoadModels(
        apiKey: String,
        customBaseUrl: String = _uiState.value.settings.customBaseUrl,
        preferredProvider: LlmProvider? = null,
        cloudflareAccountId: String = _uiState.value.settings.cloudflareAccountId,
        cloudflareGatewayId: String = _uiState.value.settings.cloudflareGatewayId
    ) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isCheckingKey = true,
                    tierStatusMessage = "Определение сервиса и загрузка моделей...",
                    needsCloudflareAccountId = false,
                    needsCloudflareGatewayId = false
                )
            }
            llmClient.detectProviderAndModels(
                apiKey = apiKey,
                customBaseUrl = customBaseUrl,
                preferredProvider = preferredProvider,
                cloudflareAccountId = cloudflareAccountId,
                cloudflareGatewayId = cloudflareGatewayId
            ).fold(
                onSuccess = { res ->
                    val currentModel = _uiState.value.settings.modelName
                    val selected = if (res.models.any { it.id == currentModel }) currentModel else res.models.firstOrNull()?.id ?: currentModel
                    val resolvedAccountId = res.detectedAccountId.ifBlank { cloudflareAccountId.trim() }
                    val newSettings = _uiState.value.settings.copy(
                        apiKey = apiKey.trim(),
                        provider = res.provider,
                        customBaseUrl = customBaseUrl.trim(),
                        cloudflareAccountId = resolvedAccountId,
                        cloudflareGatewayId = cloudflareGatewayId.trim(),
                        modelName = selected
                    )
                    val modelIds = res.models.map { it.id }
                    autoSaveApiKeyProfile(newSettings, modelIds)
                    updateSettings(newSettings)
                    _uiState.update {
                        it.copy(
                            keyTier = res.tier,
                            availableModels = res.models,
                            tierStatusMessage = res.statusMessage,
                            isCheckingKey = false,
                            needsCloudflareAccountId = res.needsCloudflareAccountId,
                            needsCloudflareGatewayId = res.needsCloudflareGatewayId
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            keyTier = ApiKeyTier.UNKNOWN,
                            tierStatusMessage = err.message ?: "Не удалось определить API",
                            isCheckingKey = false
                        )
                    }
                }
            )
        }
    }

    fun onFolderSelected(uri: Uri) {
        prefs.edit().putString("folder_uri", uri.toString()).apply()
        _uiState.update { it.copy(folderUri = uri) }
        refreshFiles(uri)
    }

    fun addExtraFolder(uri: Uri) {
        val name = fileManager.getRootName(uri)
        val idx = _uiState.value.extraFolders.size + 2
        val folder = ExtraFolder(alias = "folder$idx", name = name, uri = uri)
        _uiState.update { it.copy(extraFolders = it.extraFolders + folder) }
    }

    fun attachUri(uri: Uri, kind: AttachmentKind?) {
        viewModelScope.launch(Dispatchers.IO) {
            fileManager.readAttachmentFromUri(uri, kind).fold(
                onSuccess = { att -> _uiState.update { it.copy(attachments = it.attachments + att) } },
                onFailure = { err -> appendMessage(ChatMessage(role = MessageRole.ERROR, text = err.message ?: "Ошибка вложения")) }
            )
        }
    }

    fun removeAttachment(id: String) {
        _uiState.update { it.copy(attachments = it.attachments.filterNot { att -> att.id == id }) }
    }

    fun refreshFiles(uri: Uri? = _uiState.value.folderUri) {
        if (uri == null) return
        viewModelScope.launch(Dispatchers.IO) {
            val name = fileManager.getRootName(uri)
            val list = fileManager.listFiles(uri, "", recursive = true, maxDepth = 3).getOrDefault(emptyList())
            _uiState.update { it.copy(folderName = name, files = list) }
        }
    }

    fun openFilePreview(item: FileItem) {
        if (item.isDirectory) return
        val uri = _uiState.value.folderUri ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val content = fileManager.readFile(uri, item.relativePath)
                .getOrElse { "Не удалось прочитать: ${it.message}" }
            _uiState.update { it.copy(selectedFilePath = item.relativePath, selectedFileContent = content) }
        }
    }

    fun closeFilePreview() {
        _uiState.update { it.copy(selectedFilePath = null, selectedFileContent = null, fileEditorStatus = "") }
    }

    fun saveEditedFile(relativePath: String, newContent: String) {
        val uri = _uiState.value.folderUri ?: return
        viewModelScope.launch(Dispatchers.IO) {
            fileManager.writeFile(uri, relativePath, newContent).fold(
                onSuccess = {
                    refreshFiles(uri)
                    _uiState.update {
                        it.copy(selectedFileContent = newContent, fileEditorStatus = "Сохранено")
                    }
                },
                onFailure = { err ->
                    _uiState.update { it.copy(fileEditorStatus = "Ошибка: ${err.message}") }
                }
            )
        }
    }

    fun createNewFile(relativePath: String) {
        val uri = _uiState.value.folderUri ?: return
        val clean = relativePath.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            fileManager.writeFile(uri, clean, "").fold(
                onSuccess = {
                    refreshFiles(uri)
                    _uiState.update {
                        it.copy(selectedFilePath = clean, selectedFileContent = "", fileEditorStatus = "Файл создан")
                    }
                },
                onFailure = { err ->
                    _uiState.update { it.copy(fileEditorStatus = "Ошибка: ${err.message}") }
                }
            )
        }
    }

    fun launchWebPreview(entryFile: String = "index.html") {
        val uri = _uiState.value.folderUri ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val cacheDir = java.io.File(getApplication<Application>().cacheDir, "web_preview")
            fileManager.exportFolderToCache(uri, cacheDir).fold(
                onSuccess = {
                    val target = java.io.File(cacheDir, entryFile)
                    if (!target.exists()) {
                        _uiState.update { it.copy(fileEditorStatus = "Файл $entryFile не найден в папке") }
                    } else {
                        _uiState.update {
                            it.copy(
                                webPreviewUrl = "file://${target.absolutePath}?t=${System.currentTimeMillis()}",
                                webConsoleLogs = emptyList(),
                                fileEditorStatus = ""
                            )
                        }
                    }
                },
                onFailure = { err ->
                    _uiState.update { it.copy(fileEditorStatus = "Ошибка превью: ${err.message}") }
                }
            )
        }
    }

    fun closeWebPreview() {
        _uiState.update { it.copy(webPreviewUrl = null, webConsoleLogs = emptyList()) }
    }

    fun appendConsoleLog(line: String) {
        _uiState.update { it.copy(webConsoleLogs = (it.webConsoleLogs + line).takeLast(50)) }
    }

    fun updateSettings(newSettings: AppSettings) {
        val prevKey = _uiState.value.settings.apiKey
        val key = newSettings.apiKey.trim()
        val url = newSettings.customBaseUrl.trim()
        val cfAcc = newSettings.cloudflareAccountId.trim()
        val cfGw = newSettings.cloudflareGatewayId.trim()
        val inferredProvider = when {
            url.contains("gateway.ai.cloudflare.com", ignoreCase = true) -> LlmProvider.CLOUDFLARE_AI_GATEWAY
            url.contains("api.cloudflare.com", ignoreCase = true) -> LlmProvider.CLOUDFLARE_WORKERS_AI
            url.isNotBlank() -> LlmProvider.CUSTOM
            newSettings.provider == LlmProvider.CLOUDFLARE_WORKERS_AI ||
                newSettings.provider == LlmProvider.CLOUDFLARE_AI_GATEWAY -> newSettings.provider
            key.isBlank() -> LlmProvider.OPENCODE_FREE
            key.startsWith("nvapi-") -> LlmProvider.NVIDIA
            key.startsWith("AIza") -> LlmProvider.GEMINI
            key.startsWith("sk-ant-") -> LlmProvider.ANTHROPIC
            key.startsWith("gsk_") -> LlmProvider.GROQ
            key.startsWith("sk-or-") -> LlmProvider.OPENROUTER
            key.startsWith("xai-") -> LlmProvider.XAI
            key != prevKey -> LlmProvider.OPENAI
            else -> newSettings.provider
        }
        val fixedSettings = newSettings.copy(
            apiKey = key,
            customBaseUrl = url,
            cloudflareAccountId = cfAcc,
            cloudflareGatewayId = cfGw,
            provider = inferredProvider
        )
        prefs.edit()
            .putString("api_key", fixedSettings.apiKey)
            .putString("provider", fixedSettings.provider.name)
            .putString("custom_base_url", fixedSettings.customBaseUrl)
            .putString("cloudflare_account_id", fixedSettings.cloudflareAccountId)
            .putString("cloudflare_gateway_id", fixedSettings.cloudflareGatewayId)
            .putString("model_name", fixedSettings.modelName)
            .putBoolean("auto_approve", fixedSettings.autoApproveWrites)
            .putBoolean("show_thoughts", fixedSettings.showThoughts)
            .putInt("max_steps", fixedSettings.maxSteps)
            .putInt("target_jdk", fixedSettings.targetJdkVersion)
            .apply()
        _uiState.update { it.copy(settings = fixedSettings) }
        if (fixedSettings.apiKey.isNotBlank() || fixedSettings.customBaseUrl.isNotBlank()) {
            val matchingModels = _uiState.value.availableModels
                .filter { it.provider == fixedSettings.provider }
                .map { it.id }
            autoSaveApiKeyProfile(fixedSettings, matchingModels)
        }
    }

    private fun autoSaveApiKeyProfile(s: AppSettings, modelIds: List<String> = emptyList()) {
        if (s.apiKey.isBlank() && s.customBaseUrl.isBlank()) return
        val current = _uiState.value.apiProfiles
        val existingIdx = current.indexOfFirst {
            it.provider == s.provider &&
                it.apiKey == s.apiKey &&
                it.customBaseUrl == s.customBaseUrl &&
                it.cloudflareAccountId == s.cloudflareAccountId &&
                it.cloudflareGatewayId == s.cloudflareGatewayId
        }
        val updated = if (existingIdx >= 0) {
            val existing = current[existingIdx]
            val mergedModels = if (modelIds.isNotEmpty()) modelIds else existing.cachedModels
            val updatedItem = existing.copy(
                modelName = s.modelName.ifBlank { existing.modelName },
                cachedModels = mergedModels
            )
            current.toMutableList().apply { set(existingIdx, updatedItem) }
        } else {
            val suffix = s.apiKey.takeLast(4).takeIf { it.isNotBlank() } ?: "Custom"
            val autoName = "${s.provider.displayName} • $suffix"
            val newProfile = ApiProfile(
                name = autoName,
                apiKey = s.apiKey,
                provider = s.provider,
                customBaseUrl = s.customBaseUrl,
                cloudflareAccountId = s.cloudflareAccountId,
                cloudflareGatewayId = s.cloudflareGatewayId,
                modelName = s.modelName,
                cachedModels = modelIds
            )
            current + newProfile
        }
        profilesStore.saveProfiles(updated)
        _uiState.update { it.copy(apiProfiles = updated) }
    }

    fun setTargetJdk(version: Int) {
        updateSettings(_uiState.value.settings.copy(targetJdkVersion = version.coerceIn(8, 25)))
    }

    fun downloadJdkToWorkspace(version: Int) {
        val uri = _uiState.value.folderUri ?: run {
            _uiState.update { it.copy(jdkStatusText = "Сначала выберите рабочую папку сверху.") }
            return
        }
        viewModelScope.launch {
            jdkManager.downloadJdkArchiveToFolder(uri, version) { status ->
                _uiState.update { it.copy(jdkStatusText = status) }
            }.fold(
                onSuccess = { msg -> refreshFiles(uri); _uiState.update { it.copy(jdkStatusText = msg) } },
                onFailure = { err -> _uiState.update { it.copy(jdkStatusText = "Ошибка: ${err.message}") } }
            )
        }
    }

    fun sendPrompt(prompt: String) {
        val trimmed = prompt.trim()
        val uri = _uiState.value.folderUri
        if (trimmed.isEmpty() || _uiState.value.isRunning) return
        if (uri == null) {
            appendMessage(ChatMessage(role = MessageRole.ERROR, text = "Сначала выберите рабочую папку сверху."))
            return
        }

        val currentAttachments = _uiState.value.attachments
        val priorMessages = _uiState.value.messages
        val recentMemory = historyStore.buildRecentTwoChatsMemory(_uiState.value.sessions, _uiState.value.activeSessionId)

        appendMessage(
            ChatMessage(
                role = MessageRole.USER,
                text = trimmed,
                attachmentNames = currentAttachments.map { it.name }
            )
        )
        _uiState.update { it.copy(isRunning = true, thinkingStatusText = "Думает...", attachments = emptyList()) }

        activeJob?.cancel()
        activeJob = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    orchestrator.runTask(
                        userPrompt = trimmed,
                        attachments = currentAttachments,
                        priorMessages = priorMessages,
                        recentChatsMemory = recentMemory,
                        folderUri = uri,
                        extraFolders = _uiState.value.extraFolders,
                        settings = _uiState.value.settings,
                        fallbackProfiles = _uiState.value.apiProfiles,
                        autoFallback429 = _uiState.value.autoFallback429,
                        onProfileSwitched = { switched -> updateSettings(switched) },
                        onStatusText = { status -> _uiState.update { it.copy(thinkingStatusText = status) } },
                        onMessage = { msg -> appendMessage(msg) },
                        onUpdateMessage = { id, transform ->
                            _uiState.update { state ->
                                val updatedMsgs = state.messages.map { if (it.id == id) transform(it) else it }
                                state.copy(messages = updatedMsgs)
                            }
                        },
                        onPendingApproval = { pending -> _uiState.update { it.copy(pendingApproval = pending) } },
                        onFilesChanged = { refreshFiles(uri) }
                    )
                }
            } catch (_: CancellationException) {
                appendMessage(ChatMessage(role = MessageRole.ASSISTANT, text = "Запрос остановлен пользователем."))
            } catch (t: Throwable) {
                appendMessage(ChatMessage(role = MessageRole.ERROR, text = "Ошибка выполнения: ${t.message ?: t::class.java.simpleName}"))
            } finally {
                _uiState.update { it.copy(isRunning = false, thinkingStatusText = "") }
                persistActiveSession()
            }
        }
    }

    fun stopGeneration() {
        activeJob?.cancel()
        activeJob = null
        _uiState.update { it.copy(isRunning = false, thinkingStatusText = "") }
    }

    fun resetUsageStats() {
        usageTracker.reset()
        _uiState.update { it.copy(usageStats = usageTracker.getStats()) }
    }

    fun toggleAutoFallback429(enabled: Boolean) {
        prefs.edit().putBoolean("auto_fallback_429", enabled).apply()
        _uiState.update { it.copy(autoFallback429 = enabled) }
    }

    fun saveCurrentAsProfile(name: String) {
        val s = _uiState.value.settings
        val cleanName = name.trim().ifBlank { s.provider.displayName }
        val matchingModels = _uiState.value.availableModels
            .filter { it.provider == s.provider }
            .map { it.id }
        val profile = ApiProfile(
            name = cleanName,
            apiKey = s.apiKey,
            provider = s.provider,
            customBaseUrl = s.customBaseUrl,
            cloudflareAccountId = s.cloudflareAccountId,
            cloudflareGatewayId = s.cloudflareGatewayId,
            modelName = s.modelName,
            cachedModels = matchingModels
        )
        val updated = _uiState.value.apiProfiles.filterNot { it.name.equals(cleanName, ignoreCase = true) } + profile
        profilesStore.saveProfiles(updated)
        _uiState.update { it.copy(apiProfiles = updated) }
    }

    fun selectProfile(profileId: String) {
        val profile = _uiState.value.apiProfiles.firstOrNull { it.id == profileId } ?: return
        val newSettings = _uiState.value.settings.copy(
            apiKey = profile.apiKey,
            provider = profile.provider,
            customBaseUrl = profile.customBaseUrl,
            cloudflareAccountId = profile.cloudflareAccountId,
            cloudflareGatewayId = profile.cloudflareGatewayId,
            modelName = profile.modelName
        )
        updateSettings(newSettings)
        checkApiKeyAndLoadModels(
            apiKey = profile.apiKey,
            customBaseUrl = profile.customBaseUrl,
            preferredProvider = profile.provider,
            cloudflareAccountId = profile.cloudflareAccountId,
            cloudflareGatewayId = profile.cloudflareGatewayId
        )
    }

    fun deleteProfile(profileId: String) {
        val updated = _uiState.value.apiProfiles.filterNot { it.id == profileId }
        profilesStore.saveProfiles(updated)
        _uiState.update { it.copy(apiProfiles = updated) }
    }

    fun revertFileChange(messageId: String) {
        val uri = _uiState.value.folderUri ?: return
        val msg = _uiState.value.messages.firstOrNull { it.id == messageId } ?: return
        val rawPath = msg.filePath ?: return
        if (msg.isReverted) return

        viewModelScope.launch(Dispatchers.IO) {
            val (targetUri, rel) = fileManager.resolveFolderUri(uri, _uiState.value.extraFolders, rawPath)
            val res = if (msg.originalContent != null) {
                fileManager.writeFile(targetUri, rel, msg.originalContent)
            } else {
                fileManager.deleteFile(targetUri, rel)
            }
            res.fold(
                onSuccess = {
                    refreshFiles(uri)
                    _uiState.update { st ->
                        st.copy(messages = st.messages.map { if (it.id == messageId) it.copy(isReverted = true) else it })
                    }
                    persistActiveSession()
                },
                onFailure = { err ->
                    appendMessage(ChatMessage(role = MessageRole.ERROR, text = "Не удалось откатить $rawPath: ${err.message}"))
                }
            )
        }
    }

    fun importGitHubRepo(repoUrl: String) {
        val uri = _uiState.value.folderUri ?: run {
            _uiState.update { it.copy(fileEditorStatus = "Сначала выберите рабочую папку сверху") }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isImportingRepo = true, fileEditorStatus = "Подготовка импорта...") }
            fileManager.importGitHubRepoZip(uri, repoUrl) { prog ->
                _uiState.update { it.copy(fileEditorStatus = prog) }
            }.fold(
                onSuccess = { count ->
                    refreshFiles(uri)
                    _uiState.update { it.copy(isImportingRepo = false, fileEditorStatus = "Импортировано файлов: $count") }
                },
                onFailure = { err ->
                    _uiState.update { it.copy(isImportingRepo = false, fileEditorStatus = "Ошибка GitHub: ${err.message}") }
                }
            )
        }
    }

    fun approveChange(approved: Boolean) {
        orchestrator.resolvePendingApproval(approved)
    }

    private fun appendMessage(msg: ChatMessage) {
        _uiState.update { it.copy(messages = it.messages + msg) }
        persistActiveSession()
    }

    private fun persistActiveSession() {
        val state = _uiState.value
        val activeId = state.activeSessionId
        val firstUser = state.messages.firstOrNull { it.role == MessageRole.USER }?.text
        val newTitle = firstUser?.take(34)?.ifBlank { "Новый чат" } ?: "Новый чат"

        val updatedSessions = state.sessions.map { s ->
            if (s.id == activeId) {
                s.copy(title = newTitle, updatedAt = System.currentTimeMillis(), messages = state.messages)
            } else s
        }.sortedByDescending { it.updatedAt }

        _uiState.update { it.copy(sessions = updatedSessions) }
        viewModelScope.launch(Dispatchers.IO) {
            historyStore.saveSessions(updatedSessions)
        }
    }
}
