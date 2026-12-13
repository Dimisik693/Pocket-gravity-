package com.pocketgravity.ide.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pocketgravity.ide.agent.AgentOrchestrator
import com.pocketgravity.ide.api.GeminiAgentClient
import com.pocketgravity.ide.files.SafFileManager
import com.pocketgravity.ide.jdk.JdkManager
import com.pocketgravity.ide.model.ApiKeyTier
import com.pocketgravity.ide.model.AppSettings
import com.pocketgravity.ide.model.ChatMessage
import com.pocketgravity.ide.model.FileItem
import com.pocketgravity.ide.model.GeminiModelOption
import com.pocketgravity.ide.model.MessageRole
import com.pocketgravity.ide.model.PendingApproval
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MainUiState(
    val messages: List<ChatMessage> = emptyList(),
    val folderUri: Uri? = null,
    val folderName: String = "Папка не выбрана",
    val files: List<FileItem> = emptyList(),
    val selectedFilePath: String? = null,
    val selectedFileContent: String? = null,
    val settings: AppSettings = AppSettings(),
    val availableModels: List<GeminiModelOption> = emptyList(),
    val keyTier: ApiKeyTier = ApiKeyTier.UNKNOWN,
    val tierStatusMessage: String = "Введите API Key и нажмите «Проверить ключ»",
    val isCheckingKey: Boolean = false,
    val isRunning: Boolean = false,
    val thinkingStatusText: String = "",
    val pendingApproval: PendingApproval? = null,
    val jdkStatusText: String = ""
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = application.getSharedPreferences("pocket_gravity_prefs", Context.MODE_PRIVATE)
    private val fileManager = SafFileManager(application)
    private val geminiClient = GeminiAgentClient()
    val jdkManager = JdkManager(fileManager)
    private val orchestrator = AgentOrchestrator(fileManager, geminiClient)

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    init {
        val savedUri = prefs.getString("folder_uri", null)?.let { Uri.parse(it) }
        val settings = AppSettings(
            apiKey = prefs.getString("api_key", "").orEmpty(),
            modelName = prefs.getString("model_name", "gemini-4-hydrogen") ?: "gemini-4-hydrogen",
            autoApproveWrites = prefs.getBoolean("auto_approve", true),
            showThoughts = prefs.getBoolean("show_thoughts", true),
            maxSteps = prefs.getInt("max_steps", 15),
            targetJdkVersion = prefs.getInt("target_jdk", 17)
        )
        val freeDefault = geminiClient.curatedCatalog.filter { !it.isPaidOnly }
        _uiState.update {
            it.copy(
                settings = settings,
                folderUri = savedUri,
                availableModels = freeDefault
            )
        }
        if (savedUri != null) refreshFiles(savedUri)
        if (settings.apiKey.isNotBlank()) checkApiKeyAndLoadModels(settings.apiKey)
    }

    fun checkApiKeyAndLoadModels(apiKey: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isCheckingKey = true, tierStatusMessage = "Проверка ключа и загрузка моделей...") }
            geminiClient.detectTierAndModels(apiKey).fold(
                onSuccess = { res ->
                    val currentModel = _uiState.value.settings.modelName
                    val selected = if (res.availableModels.any { it.id == currentModel }) {
                        currentModel
                    } else {
                        res.availableModels.firstOrNull()?.id ?: "gemini-4-hydrogen"
                    }
                    _uiState.update { state ->
                        state.copy(
                            keyTier = res.tier,
                            availableModels = res.availableModels,
                            tierStatusMessage = res.statusMessage,
                            isCheckingKey = false,
                            settings = state.settings.copy(modelName = selected)
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            keyTier = ApiKeyTier.UNKNOWN,
                            tierStatusMessage = err.message ?: "Ошибка проверки ключа",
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
        _uiState.update { it.copy(selectedFilePath = null, selectedFileContent = null) }
    }

    fun updateSettings(newSettings: AppSettings) {
        prefs.edit()
            .putString("api_key", newSettings.apiKey)
            .putString("model_name", newSettings.modelName)
            .putBoolean("auto_approve", newSettings.autoApproveWrites)
            .putBoolean("show_thoughts", newSettings.showThoughts)
            .putInt("max_steps", newSettings.maxSteps)
            .putInt("target_jdk", newSettings.targetJdkVersion)
            .apply()
        _uiState.update { it.copy(settings = newSettings) }
    }

    fun setTargetJdk(version: Int) {
        val updated = _uiState.value.settings.copy(targetJdkVersion = version.coerceIn(8, 25))
        updateSettings(updated)
    }

    fun downloadJdkToWorkspace(version: Int) {
        val uri = _uiState.value.folderUri
        if (uri == null) {
            _uiState.update { it.copy(jdkStatusText = "Сначала выберите рабочую папку сверху.") }
            return
        }
        viewModelScope.launch {
            jdkManager.downloadJdkArchiveToFolder(uri, version) { status ->
                _uiState.update { it.copy(jdkStatusText = status) }
            }.fold(
                onSuccess = { msg ->
                    refreshFiles(uri)
                    _uiState.update { it.copy(jdkStatusText = msg) }
                },
                onFailure = { err ->
                    _uiState.update { it.copy(jdkStatusText = "Ошибка: ${err.message}") }
                }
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

        appendMessage(ChatMessage(role = MessageRole.USER, text = trimmed))
        _uiState.update { it.copy(isRunning = true, thinkingStatusText = "Думает...") }

        viewModelScope.launch {
            orchestrator.runTask(
                userPrompt = trimmed,
                folderUri = uri,
                settings = _uiState.value.settings,
                onStatusText = { status ->
                    _uiState.update { it.copy(thinkingStatusText = status) }
                },
                onMessage = { msg -> appendMessage(msg) },
                onUpdateMessage = { id, transform ->
                    _uiState.update { state ->
                        state.copy(messages = state.messages.map { if (it.id == id) transform(it) else it })
                    }
                },
                onPendingApproval = { pending ->
                    _uiState.update { it.copy(pendingApproval = pending) }
                },
                onFilesChanged = { refreshFiles(uri) }
            )
            _uiState.update { it.copy(isRunning = false, thinkingStatusText = "") }
        }
    }

    fun approveChange(approved: Boolean) {
        orchestrator.resolvePendingApproval(approved)
    }

    fun clearChat() {
        _uiState.update { it.copy(messages = emptyList()) }
    }

    private fun appendMessage(msg: ChatMessage) {
        _uiState.update { it.copy(messages = it.messages + msg) }
    }
}
