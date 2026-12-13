package com.pocketgravity.ide.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pocketgravity.ide.model.ApiKeyTier
import com.pocketgravity.ide.model.AppSettings
import com.pocketgravity.ide.model.ChatMessage
import com.pocketgravity.ide.model.FileItem
import com.pocketgravity.ide.model.MessageRole

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    viewModel: MainViewModel,
    onPickFolder: () -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    var selectedTab by remember { mutableIntStateOf(0) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("PocketGravity IDE", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "${state.folderName} • JDK ${state.settings.targetJdkVersion}",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable { onPickFolder() }
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onPickFolder) {
                        Icon(Icons.Default.FolderOpen, contentDescription = "Выбрать папку")
                    }
                    IconButton(onClick = { viewModel.clearChat() }) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = "Очистить чат")
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.SmartToy, contentDescription = null) },
                    label = { Text("Агент") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.Folder, contentDescription = null) },
                    label = { Text("Файлы") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.Code, contentDescription = null) },
                    label = { Text("JDK") }
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                    label = { Text("Настройки") }
                )
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when (selectedTab) {
                0 -> AgentChatTab(
                    state = state,
                    onSend = { viewModel.sendPrompt(it) },
                    onApprove = { viewModel.approveChange(it) }
                )
                1 -> FilesTab(
                    files = state.files,
                    selectedPath = state.selectedFilePath,
                    selectedContent = state.selectedFileContent,
                    onRefresh = { viewModel.refreshFiles() },
                    onOpenFile = { viewModel.openFilePreview(it) },
                    onClosePreview = { viewModel.closeFilePreview() }
                )
                2 -> JdkTab(
                    state = state,
                    viewModel = viewModel
                )
                3 -> SettingsTab(
                    state = state,
                    onCheckKey = { viewModel.checkApiKeyAndLoadModels(it) },
                    onSave = { viewModel.updateSettings(it) }
                )
            }
        }
    }
}

@Composable
private fun ThinkingDotsBubble(statusText: String) {
    val infiniteTransition = rememberInfiniteTransition(label = "dots")
    val dot1 by infiniteTransition.animateFloat(
        initialValue = 0.25f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(450), RepeatMode.Reverse),
        label = "d1"
    )
    val dot2 by infiniteTransition.animateFloat(
        initialValue = 0.25f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(450, delayMillis = 150), RepeatMode.Reverse),
        label = "d2"
    )
    val dot3 by infiniteTransition.animateFloat(
        initialValue = 0.25f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(450, delayMillis = 300), RepeatMode.Reverse),
        label = "d3"
    )

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.padding(vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = statusText.ifBlank { "Думает" },
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.primary
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.size(7.dp).alpha(dot1).background(MaterialTheme.colorScheme.primary, CircleShape))
                Box(Modifier.size(7.dp).alpha(dot2).background(MaterialTheme.colorScheme.primary, CircleShape))
                Box(Modifier.size(7.dp).alpha(dot3).background(MaterialTheme.colorScheme.primary, CircleShape))
            }
        }
    }
}

@Composable
private fun AgentChatTab(
    state: MainUiState,
    onSend: (String) -> Unit,
    onApprove: (Boolean) -> Unit
) {
    var inputText by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(state.messages.size, state.isRunning) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem(state.messages.size - 1)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (state.messages.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Выберите папку проекта, укажите Gemini API Key в Настройках и поставьте задачу.\n\nСовет: начните сообщение с /agent, чтобы запустить Арену из 2–15 конкурирующих агентов.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 14.sp
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 12.dp)
            ) {
                items(state.messages, key = { it.id }) { msg ->
                    ChatBubble(msg = msg, onApprove = onApprove)
                }
                if (state.isRunning) {
                    item {
                        ThinkingDotsBubble(statusText = state.thinkingStatusText)
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it },
                placeholder = { Text("Задача или /agent задача...") },
                modifier = Modifier.weight(1f),
                maxLines = 4
            )
            Spacer(modifier = Modifier.width(8.dp))
            IconButton(
                onClick = {
                    if (inputText.isNotBlank()) {
                        onSend(inputText)
                        inputText = ""
                    }
                },
                enabled = !state.isRunning && inputText.isNotBlank()
            ) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Отправить")
            }
        }
    }
}

@Composable
private fun ChatBubble(
    msg: ChatMessage,
    onApprove: (Boolean) -> Unit
) {
    when (msg.role) {
        MessageRole.USER -> {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.widthIn(max = 300.dp)
                ) {
                    Text(
                        text = msg.text,
                        modifier = Modifier.padding(12.dp),
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        }

        MessageRole.ASSISTANT -> {
            var thoughtsExpanded by remember { mutableStateOf(false) }
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    if (!msg.thoughts.isNullOrBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 8.dp)
                                .clickable { thoughtsExpanded = !thoughtsExpanded }
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Text(
                                    text = if (thoughtsExpanded) "▼ Мысли нейросети" else "▶ Показать мысли нейросети",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                if (thoughtsExpanded) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = msg.thoughts,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                    if (msg.text.isNotBlank()) {
                        Text(text = msg.text)
                    }
                }
            }
        }

        MessageRole.FILE_CHANGE -> {
            Surface(
                color = Color(0xFF121821),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = msg.filePath ?: msg.text,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (msg.addedLines > 0) {
                            Text(
                                text = "+${msg.addedLines}",
                                color = NeonGreen,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp
                            )
                        }
                        if (msg.removedLines > 0) {
                            Text(
                                text = "-${msg.removedLines}",
                                color = NeonRed,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp
                            )
                        }
                    }
                }
            }
        }

        MessageRole.TOOL_CALL, MessageRole.TOOL_RESULT -> {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(8.dp)) {
                    Text(
                        text = "⚡ ${msg.toolName.orEmpty()}",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        fontFamily = FontFamily.Monospace
                    )
                    if (msg.text.isNotBlank()) {
                        Text(
                            text = msg.text,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        MessageRole.ARENA_SUMMARY -> {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "🏟️ ${msg.text}",
                    modifier = Modifier.padding(12.dp),
                    fontWeight = FontWeight.Medium,
                    fontSize = 13.sp
                )
            }
        }

        MessageRole.DIFF_APPROVAL -> {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(12.dp),
                tonalElevation = 2.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(msg.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (msg.addedLines > 0) {
                                Text("+${msg.addedLines}", color = NeonGreen, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                            }
                            if (msg.removedLines > 0) {
                                Text("-${msg.removedLines}", color = NeonRed, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = msg.diffPreview.orEmpty(),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = Color(0xFF9DD2FF),
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF0D1117), RoundedCornerShape(6.dp))
                            .padding(8.dp)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    if (!msg.isResolved) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { onApprove(true) }) { Text("Принять") }
                            OutlinedButton(onClick = { onApprove(false) }) { Text("Отклонить") }
                        }
                    } else {
                        Text(
                            text = if (msg.isApproved) "Принято" else "Отклонено",
                            fontSize = 12.sp,
                            color = if (msg.isApproved) NeonGreen else NeonRed
                        )
                    }
                }
            }
        }

        MessageRole.ERROR -> {
            Surface(
                color = MaterialTheme.colorScheme.error.copy(alpha = 0.15f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = msg.text,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(12.dp),
                    fontSize = 13.sp
                )
            }
        }
    }
}

@Composable
private fun FilesTab(
    files: List<FileItem>,
    selectedPath: String?,
    selectedContent: String?,
    onRefresh: () -> Unit,
    onOpenFile: (FileItem) -> Unit,
    onClosePreview: () -> Unit
) {
    if (selectedPath != null && selectedContent != null) {
        Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClosePreview) {
                    Icon(Icons.Default.ArrowBack, contentDescription = "Назад")
                }
                Text(selectedPath, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            }
            HorizontalDivider()
            Text(
                text = selectedContent,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(top = 8.dp)
            )
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Дерево рабочей папки", fontWeight = FontWeight.SemiBold)
            TextButton(onClick = onRefresh) { Text("Обновить") }
        }
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(files, key = { it.relativePath }) { item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenFile(item) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (item.isDirectory) Icons.Default.Folder else Icons.Default.Description,
                        contentDescription = null,
                        tint = if (item.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = item.relativePath,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun JdkTab(
    state: MainUiState,
    viewModel: MainViewModel
) {
    val clipboard = LocalClipboardManager.current
    val selectedJdk = state.settings.targetJdkVersion
    val termuxCmd = remember(selectedJdk) { viewModel.jdkManager.getTermuxCommand(selectedJdk) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Управление JDK (8–25)", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Text(
            "Выберите версию JDK для проекта. Агент будет учитывать её при генерации кода и настройке Gradle.",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            viewModel.jdkManager.supportedVersions.forEach { ver ->
                FilterChip(
                    selected = selectedJdk == ver,
                    onClick = { viewModel.setTargetJdk(ver) },
                    label = { Text("JDK $ver") }
                )
            }
        }

        Button(
            onClick = { viewModel.downloadJdkToWorkspace(selectedJdk) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Скачать JDK $selectedJdk (ARM64) в папку проекта")
        }

        if (state.jdkStatusText.isNotBlank()) {
            Text(state.jdkStatusText, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        }

        HorizontalDivider()

        Text("Команда установки в Termux для JDK $selectedJdk:", fontWeight = FontWeight.Medium, fontSize = 14.sp)
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = termuxCmd,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                modifier = Modifier.padding(10.dp)
            )
        }
        OutlinedButton(
            onClick = { clipboard.setText(AnnotatedString(termuxCmd)) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Скопировать команду для Termux")
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsTab(
    state: MainUiState,
    onCheckKey: (String) -> Unit,
    onSave: (AppSettings) -> Unit
) {
    var apiKey by remember(state.settings) { mutableStateOf(state.settings.apiKey) }
    var selectedModel by remember(state.settings) { mutableStateOf(state.settings.modelName) }
    var autoApprove by remember(state.settings) { mutableStateOf(state.settings.autoApproveWrites) }
    var showThoughts by remember(state.settings) { mutableStateOf(state.settings.showThoughts) }
    var maxSteps by remember(state.settings) { mutableStateOf(state.settings.maxSteps.toString()) }
    var dropdownExpanded by remember { mutableStateOf(false) }
    var savedBanner by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Настройки AI-агента", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)

        OutlinedTextField(
            value = apiKey,
            onValueChange = { apiKey = it; savedBanner = false },
            label = { Text("Gemini API Key") },
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )

        OutlinedButton(
            onClick = { onCheckKey(apiKey) },
            enabled = !state.isCheckingKey && apiKey.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (state.isCheckingKey) "Проверка ключа..." else "Проверить ключ и обновить модели")
        }

        val tierColor = when (state.keyTier) {
            ApiKeyTier.PAID -> NeonGreen
            ApiKeyTier.FREE -> MaterialTheme.colorScheme.primary
            ApiKeyTier.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
        }
        Text(state.tierStatusMessage, fontSize = 12.sp, color = tierColor)

        ExposedDropdownMenuBox(
            expanded = dropdownExpanded,
            onExpandedChange = { dropdownExpanded = !dropdownExpanded }
        ) {
            OutlinedTextField(
                value = selectedModel,
                onValueChange = {},
                readOnly = true,
                label = { Text("Модель Google AI") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = dropdownExpanded) },
                modifier = Modifier
                    .menuAnchor()
                    .fillMaxWidth()
            )
            ExposedDropdownMenu(
                expanded = dropdownExpanded,
                onDismissRequest = { dropdownExpanded = false }
            ) {
                state.availableModels.forEach { option ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(
                                    text = if (option.isPaidOnly) "${option.displayName} [Paid]" else "${option.displayName} [Free]",
                                    fontWeight = FontWeight.Medium
                                )
                                Text(option.description, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        },
                        onClick = {
                            selectedModel = option.id
                            dropdownExpanded = false
                            savedBanner = false
                        }
                    )
                }
            }
        }

        OutlinedTextField(
            value = maxSteps,
            onValueChange = { maxSteps = it.filter { ch -> ch.isDigit() }; savedBanner = false },
            label = { Text("Макс. шагов за задачу") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Полный автономный режим (Full)", fontWeight = FontWeight.Medium)
                Text(
                    "Автоматически менять файлы без паузы на подтверждение",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(checked = autoApprove, onCheckedChange = { autoApprove = it; savedBanner = false })
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Показывать мысли нейросети", fontWeight = FontWeight.Medium)
                Text(
                    "Сворачиваемый блок рассуждений модели в чате",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(checked = showThoughts, onCheckedChange = { showThoughts = it; savedBanner = false })
        }

        Button(
            onClick = {
                onSave(
                    AppSettings(
                        apiKey = apiKey.trim(),
                        modelName = selectedModel.trim().ifEmpty { "gemini-4-hydrogen" },
                        autoApproveWrites = autoApprove,
                        showThoughts = showThoughts,
                        maxSteps = maxSteps.toIntOrNull()?.coerceIn(1, 50) ?: 15,
                        targetJdkVersion = state.settings.targetJdkVersion
                    )
                )
                savedBanner = true
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Сохранить настройки")
        }

        if (savedBanner) {
            Text("Настройки сохранены.", color = NeonGreen, fontSize = 13.sp)
        }
    }
}
