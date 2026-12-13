package com.pocketgravity.ide.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pocketgravity.ide.model.ApiKeyTier
import com.pocketgravity.ide.model.AppSettings
import com.pocketgravity.ide.model.ChatMessage
import com.pocketgravity.ide.model.FileItem
import com.pocketgravity.ide.model.LlmProvider
import com.pocketgravity.ide.model.MessageRole
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    viewModel: MainViewModel,
    onPickFolder: () -> Unit,
    onPickExtraFolder: () -> Unit,
    onAttachFile: () -> Unit,
    onAttachImage: () -> Unit,
    onAttachVideo: () -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    var selectedTab by remember { mutableIntStateOf(0) }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var showSplash by remember { mutableStateOf(true) }
    var showUsageDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        delay(1300)
        showSplash = false
    }

    Box(modifier = Modifier.fillMaxSize()) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = true,
            drawerContent = {
                ModalDrawerSheet(
                    modifier = Modifier.width(300.dp),
                    drawerContainerColor = Color(0xFF11161E)
                ) {
                    Column(modifier = Modifier.fillMaxSize().padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("История чатов", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                RotatingLimitRing(onClick = { showUsageDialog = true })
                                IconButton(onClick = {
                                    viewModel.startNewChat()
                                    scope.launch { drawerState.close() }
                                }) {
                                    Icon(Icons.Default.AddComment, contentDescription = "Новый чат", tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Button(
                            onClick = {
                                viewModel.startNewChat()
                                scope.launch { drawerState.close() }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("+ Новый чат")
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        HorizontalDivider()
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            contentPadding = PaddingValues(vertical = 8.dp)
                        ) {
                            itemsIndexed(state.sessions, key = { idx, s -> "${s.id}_$idx" }) { _, session ->
                                val isActive = session.id == state.activeSessionId
                                Surface(
                                    color = if (isActive) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else Color.Transparent,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            viewModel.selectSession(session.id)
                                            scope.launch { drawerState.close() }
                                        }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            Icons.Default.ChatBubbleOutline,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                            tint = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = session.title,
                                            fontSize = 13.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        IconButton(
                                            onClick = { viewModel.deleteSession(session.id) },
                                            modifier = Modifier.size(24.dp)
                                        ) {
                                            Icon(Icons.Default.Close, contentDescription = "Удалить", modifier = Modifier.size(14.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        ) {
            Scaffold(
                topBar = {
                    TopAppBar(
                        navigationIcon = {
                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                Icon(Icons.Default.Menu, contentDescription = "История чатов")
                            }
                        },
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
                            IconButton(onClick = { viewModel.startNewChat() }) {
                                Icon(Icons.Default.Add, contentDescription = "Новый чат")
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
                            onStop = { viewModel.stopGeneration() },
                            onApprove = { viewModel.approveChange(it) },
                            onRevertChange = { viewModel.revertFileChange(it) },
                            onRemoveAttachment = { viewModel.removeAttachment(it) },
                            onAttachFile = onAttachFile,
                            onAttachImage = onAttachImage,
                            onAttachVideo = onAttachVideo,
                            onAddExtraFolder = onPickExtraFolder
                        )
                        1 -> FilesTab(
                            state = state,
                            onRefresh = { viewModel.refreshFiles() },
                            onOpenFile = { viewModel.openFilePreview(it) },
                            onClosePreview = { viewModel.closeFilePreview() },
                            onSaveFile = { path, content -> viewModel.saveEditedFile(path, content) },
                            onCreateFile = { name -> viewModel.createNewFile(name) },
                            onImportGitHub = { url -> viewModel.importGitHubRepo(url) },
                            onLaunchWeb = { entry -> viewModel.launchWebPreview(entry) },
                            onCloseWeb = { viewModel.closeWebPreview() },
                            onConsoleLog = { log -> viewModel.appendConsoleLog(log) },
                            onAddExtraFolder = onPickExtraFolder
                        )
                        2 -> JdkTab(state = state, viewModel = viewModel)
                        3 -> SettingsTab(
                            state = state,
                            onCheckKey = { key, url, prov, accId, gwId ->
                                viewModel.checkApiKeyAndLoadModels(key, url, prov, accId, gwId)
                            },
                            onSave = { viewModel.updateSettings(it) },
                            onSaveProfile = { viewModel.saveCurrentAsProfile(it) },
                            onSelectProfile = { viewModel.selectProfile(it) },
                            onDeleteProfile = { viewModel.deleteProfile(it) },
                            onToggleAutoFallback = { viewModel.toggleAutoFallback429(it) }
                        )
                    }
                }
            }
        }

        if (showUsageDialog) {
            AlertDialog(
                onDismissRequest = { showUsageDialog = false },
                title = { Text("Использование лимита", fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("5-ти часовой = ${state.usageStats.fiveHourPercent}%", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Text("Недельный лимит = ${state.usageStats.weeklyPercent}%", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Text("Месячный лимит = ${state.usageStats.monthlyPercent}%", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Запросов: ${state.usageStats.fiveHourCount}/50 • ${state.usageStats.weeklyCount}/500 • ${state.usageStats.monthlyCount}/2000",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showUsageDialog = false }) {
                        Text("Закрыть")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { viewModel.resetUsageStats() }) {
                        Text("Сбросить", color = NeonRed)
                    }
                }
            )
        }

        AnimatedVisibility(
            visible = showSplash,
            exit = fadeOut(animationSpec = tween(450))
        ) {
            AntigravitySplashOverlay()
        }
    }
}

@Composable
private fun RotatingLimitRing(onClick: () -> Unit) {
    val infiniteTransition = rememberInfiniteTransition(label = "limit_ring")
    val angle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "ring_angle"
    )
    Box(
        modifier = Modifier
            .size(36.dp)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(26.dp)) {
            val strokePx = 3.dp.toPx()
            rotate(degrees = angle) {
                drawArc(
                    brush = Brush.sweepGradient(
                        colors = listOf(
                            Color(0xFF4F9CFF),
                            NeonGreen,
                            Color(0xFF8B5CF6),
                            Color(0xFF4F9CFF)
                        )
                    ),
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round)
                )
            }
        }
    }
}

@Composable
private fun AntigravitySplashOverlay() {
    val scale = remember { Animatable(0.6f) }
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        scale.animateTo(1.0f, animationSpec = spring(dampingRatio = 0.65f, stiffness = 260f))
    }
    LaunchedEffect(Unit) {
        alpha.animateTo(1f, animationSpec = tween(500))
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(Color(0xFF162447), Color(0xFF0D1117))
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.scale(scale.value).alpha(alpha.value)
        ) {
            Canvas(modifier = Modifier.size(110.dp)) {
                val w = size.width
                val h = size.height
                drawCircle(
                    color = Color(0xFF4F9CFF).copy(alpha = 0.28f),
                    radius = w * 0.48f,
                    style = Stroke(width = 4f)
                )
                val triangle = Path().apply {
                    moveTo(w * 0.5f, h * 0.16f)
                    lineTo(w * 0.80f, h * 0.78f)
                    lineTo(w * 0.63f, h * 0.78f)
                    lineTo(w * 0.50f, h * 0.48f)
                    lineTo(w * 0.37f, h * 0.78f)
                    lineTo(w * 0.20f, h * 0.78f)
                    close()
                }
                drawPath(triangle, color = Color(0xFF4F9CFF))
                drawCircle(
                    color = NeonGreen,
                    radius = 7f,
                    center = Offset(w * 0.5f, h * 0.72f)
                )
            }
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "PocketGravity",
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFFE6EDF3)
            )
            Text(
                text = "Autonomous Mobile AI IDE",
                fontSize = 12.sp,
                color = Color(0xFF4F9CFF)
            )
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
    onStop: () -> Unit,
    onApprove: (Boolean) -> Unit,
    onRevertChange: (String) -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onAttachFile: () -> Unit,
    onAttachImage: () -> Unit,
    onAttachVideo: () -> Unit,
    onAddExtraFolder: () -> Unit
) {
    var inputText by remember { mutableStateOf("") }
    var plusMenuExpanded by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(state.messages.size, state.isRunning) {
        if (state.messages.isNotEmpty()) {
            runCatching { listState.scrollToItem(state.messages.size - 1) }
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
                    text = "Свайпните слева направо для истории чатов.\nНажмите «+» слева от поля ввода, чтобы прикрепить файл, фото, видео или ещё одну папку.\nКоманда /agent запускает Арену из 2–15 агентов.",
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
                itemsIndexed(state.messages, key = { idx, m -> "${m.id}_$idx" }) { _, msg ->
                    ChatBubble(msg = msg, onApprove = onApprove, onRevert = { onRevertChange(msg.id) })
                }
                if (state.isRunning) {
                    item {
                        ThinkingDotsBubble(statusText = state.thinkingStatusText)
                    }
                }
            }
        }

        if (state.attachments.isNotEmpty() || state.extraFolders.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                state.extraFolders.forEach { folder ->
                    AssistChip(
                        onClick = {},
                        label = { Text("@${folder.alias}: ${folder.name}", fontSize = 11.sp) },
                        leadingIcon = { Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(14.dp)) }
                    )
                }
                state.attachments.forEach { att ->
                    InputChip(
                        selected = true,
                        onClick = { onRemoveAttachment(att.id) },
                        label = { Text(att.name, fontSize = 11.sp, maxLines = 1) },
                        trailingIcon = { Icon(Icons.Default.Close, contentDescription = "Убрать", modifier = Modifier.size(14.dp)) }
                    )
                }
            }
        }

        val atTokenMatch = remember(inputText) {
            Regex("(?:^|\\s)@([A-Za-z0-9_./-]*)$").find(inputText)
        }
        val atSuggestions = remember(atTokenMatch, state.files) {
            val q = atTokenMatch?.groupValues?.getOrNull(1)
            if (q == null) emptyList()
            else state.files.filter { !it.isDirectory && it.relativePath.contains(q, ignoreCase = true) }.take(6)
        }

        if (atSuggestions.isNotEmpty()) {
            Surface(
                color = Color(0xFF151C26),
                tonalElevation = 4.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)) {
                    atSuggestions.forEach { file ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    val match = atTokenMatch ?: return@clickable
                                    val prefixStart = if (match.value.startsWith("@")) match.range.first else match.range.first + 1
                                    inputText = inputText.substring(0, prefixStart) + "@${file.relativePath} "
                                }
                                .padding(vertical = 6.dp, horizontal = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Description, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(file.relativePath, fontFamily = FontFamily.Monospace, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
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
            Box {
                IconButton(onClick = { plusMenuExpanded = true }) {
                    Icon(Icons.Default.AddCircleOutline, contentDescription = "Прикрепить", tint = MaterialTheme.colorScheme.primary)
                }
                DropdownMenu(
                    expanded = plusMenuExpanded,
                    onDismissRequest = { plusMenuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("Прикрепить файл") },
                        leadingIcon = { Icon(Icons.Default.AttachFile, contentDescription = null) },
                        onClick = { plusMenuExpanded = false; onAttachFile() }
                    )
                    DropdownMenuItem(
                        text = { Text("Прикрепить фото") },
                        leadingIcon = { Icon(Icons.Default.Image, contentDescription = null) },
                        onClick = { plusMenuExpanded = false; onAttachImage() }
                    )
                    DropdownMenuItem(
                        text = { Text("Прикрепить видео") },
                        leadingIcon = { Icon(Icons.Default.Videocam, contentDescription = null) },
                        onClick = { plusMenuExpanded = false; onAttachVideo() }
                    )
                    DropdownMenuItem(
                        text = { Text("Добавить ещё папку") },
                        leadingIcon = { Icon(Icons.Default.CreateNewFolder, contentDescription = null) },
                        onClick = { plusMenuExpanded = false; onAddExtraFolder() }
                    )
                }
            }

            OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it },
                placeholder = { Text("Задача или /agent задача...") },
                modifier = Modifier.weight(1f),
                maxLines = 4
            )
            Spacer(modifier = Modifier.width(6.dp))
            if (state.isRunning) {
                IconButton(onClick = onStop) {
                    Icon(Icons.Default.Stop, contentDescription = "Остановить", tint = NeonRed)
                }
            } else {
                IconButton(
                    onClick = {
                        if (inputText.isNotBlank()) {
                            onSend(inputText)
                            inputText = ""
                        }
                    },
                    enabled = inputText.isNotBlank()
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Отправить")
                }
            }
        }
    }
}

@Composable
private fun ChatBubble(
    msg: ChatMessage,
    onApprove: (Boolean) -> Unit,
    onRevert: () -> Unit
) {
    when (msg.role) {
        MessageRole.USER -> {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.widthIn(max = 300.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        if (msg.attachmentNames.isNotEmpty()) {
                            Text(
                                text = "Вложения: ${msg.attachmentNames.joinToString(", ")}",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                        }
                        Text(text = msg.text, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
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
            var showDiffDialog by remember { mutableStateOf(false) }
            if (showDiffDialog) {
                AlertDialog(
                    onDismissRequest = { showDiffDialog = false },
                    title = {
                        Text(msg.filePath ?: "Diff", fontFamily = FontFamily.Monospace, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    text = {
                        Column(
                            modifier = Modifier
                                .heightIn(max = 360.dp)
                                .verticalScroll(rememberScrollState())
                                .horizontalScroll(rememberScrollState())
                                .background(Color(0xFF0D1117), RoundedCornerShape(8.dp))
                                .padding(8.dp)
                        ) {
                            val lines = (msg.diffPreview ?: "Нет подробного diff").lines()
                            lines.forEach { line ->
                                val lineColor = when {
                                    line.startsWith("+") -> NeonGreen
                                    line.startsWith("-") -> NeonRed
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                                Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = lineColor)
                            }
                        }
                    },
                    confirmButton = {
                        if (!msg.isReverted) {
                            Button(onClick = { onRevert(); showDiffDialog = false }) {
                                Text("Откатить (Revert)")
                            }
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showDiffDialog = false }) { Text("Закрыть") }
                    }
                )
            }
            Surface(
                color = Color(0xFF121821),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showDiffDialog = true }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (msg.isReverted) "↩ ${msg.filePath ?: msg.text} (откачено)" else (msg.filePath ?: msg.text),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (msg.isReverted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (msg.addedLines > 0) {
                            Text("+${msg.addedLines}", color = NeonGreen, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                        if (msg.removedLines > 0) {
                            Text("-${msg.removedLines}", color = NeonRed, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                        Text("Diff", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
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
                            if (msg.addedLines > 0) Text("+${msg.addedLines}", color = NeonGreen, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                            if (msg.removedLines > 0) Text("-${msg.removedLines}", color = NeonRed, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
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
    state: MainUiState,
    onRefresh: () -> Unit,
    onOpenFile: (FileItem) -> Unit,
    onClosePreview: () -> Unit,
    onSaveFile: (String, String) -> Unit,
    onCreateFile: (String) -> Unit,
    onImportGitHub: (String) -> Unit,
    onLaunchWeb: (String) -> Unit,
    onCloseWeb: () -> Unit,
    onConsoleLog: (String) -> Unit,
    onAddExtraFolder: () -> Unit
) {
    if (state.webPreviewUrl != null) {
        var webViewRef by remember { mutableStateOf<android.webkit.WebView?>(null) }
        var showConsole by remember { mutableStateOf(false) }

        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onCloseWeb) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Закрыть")
                    }
                    Text("WebView Превью", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                }
                Row {
                    TextButton(onClick = { showConsole = !showConsole }) {
                        Text("Консоль (${state.webConsoleLogs.size})")
                    }
                    IconButton(onClick = { webViewRef?.reload() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Обновить")
                    }
                }
            }
            HorizontalDivider()
            androidx.compose.ui.viewinterop.AndroidView(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                factory = { ctx ->
                    android.webkit.WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.allowFileAccess = true
                        @Suppress("DEPRECATION")
                        settings.allowFileAccessFromFileURLs = true
                        @Suppress("DEPRECATION")
                        settings.allowUniversalAccessFromFileURLs = true
                        webViewClient = android.webkit.WebViewClient()
                        webChromeClient = object : android.webkit.WebChromeClient() {
                            override fun onConsoleMessage(msg: android.webkit.ConsoleMessage?): Boolean {
                                if (msg != null) {
                                    onConsoleLog("[${msg.messageLevel().name}] ${msg.message()} (стр. ${msg.lineNumber()})")
                                }
                                return true
                            }
                        }
                        tag = state.webPreviewUrl
                        loadUrl(state.webPreviewUrl)
                        webViewRef = this
                    }
                },
                update = { wv ->
                    if (wv.tag != state.webPreviewUrl) {
                        wv.tag = state.webPreviewUrl
                        wv.loadUrl(state.webPreviewUrl)
                    }
                }
            )
            DisposableEffect(Unit) {
                onDispose {
                    runCatching {
                        webViewRef?.stopLoading()
                        webViewRef?.destroy()
                    }
                }
            }
            if (showConsole) {
                Surface(
                    color = Color(0xFF0D1117),
                    modifier = Modifier.fillMaxWidth().height(150.dp)
                ) {
                    LazyColumn(modifier = Modifier.padding(8.dp)) {
                        items(state.webConsoleLogs) { log ->
                            Text(log, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = Color(0xFF9DD2FF))
                        }
                    }
                }
            }
        }
        return
    }

    if (state.selectedFilePath != null && state.selectedFileContent != null) {
        var editedValue by remember(state.selectedFilePath, state.selectedFileContent) {
            mutableStateOf(TextFieldValue(state.selectedFileContent))
        }
        val syntaxVisual = remember { CodeSyntaxTransformation() }
        val isModified = editedValue.text != state.selectedFileContent
        val isHtml = state.selectedFilePath.endsWith(".html", ignoreCase = true) ||
            state.selectedFilePath.endsWith(".htm", ignoreCase = true)
        val lineCount = remember(editedValue.text) { editedValue.text.count { it == '\n' } + 1 }
        val qChar = '"'
        val quickSymbols = remember { listOf("{", "}", "(", ")", "[", "]", ";", "=", qChar.toString(), "'", "<", ">", "/", "->", "    ") }

        Column(modifier = Modifier.fillMaxSize().padding(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    IconButton(onClick = onClosePreview) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Назад")
                    }
                    Text(
                        text = if (isModified) "• ${state.selectedFilePath}" else state.selectedFilePath,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row {
                    if (isHtml) {
                        IconButton(onClick = {
                            if (isModified) onSaveFile(state.selectedFilePath, editedValue.text)
                            onLaunchWeb(state.selectedFilePath)
                        }) {
                            Icon(Icons.Default.PlayArrow, contentDescription = "Запустить в WebView", tint = NeonGreen)
                        }
                    }
                    IconButton(
                        onClick = { onSaveFile(state.selectedFilePath, editedValue.text) },
                        enabled = isModified
                    ) {
                        Icon(
                            Icons.Default.Save,
                            contentDescription = "Сохранить",
                            tint = if (isModified) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            if (state.fileEditorStatus.isNotBlank()) {
                Text(
                    text = state.fileEditorStatus,
                    fontSize = 11.sp,
                    color = NeonGreen,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                )
            }
            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                quickSymbols.forEach { sym ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.clickable {
                            val t = editedValue.text
                            val sel = editedValue.selection
                            val start = sel.start.coerceIn(0, t.length)
                            val end = sel.end.coerceIn(0, t.length)
                            val minIdx = minOf(start, end)
                            val maxIdx = maxOf(start, end)
                            val nextText = t.substring(0, minIdx) + sym + t.substring(maxIdx)
                            editedValue = TextFieldValue(nextText, TextRange(minIdx + sym.length))
                        }
                    ) {
                        Text(
                            text = if (sym == "    ") "TAB" else sym,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                        )
                    }
                }
            }
            Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .width(34.dp)
                        .fillMaxHeight()
                        .background(Color(0xFF0D1117))
                        .verticalScroll(rememberScrollState())
                        .padding(top = 14.dp, end = 4.dp),
                    horizontalAlignment = Alignment.End
                ) {
                    for (n in 1..minOf(lineCount, 400)) {
                        Text(
                            text = n.toString(),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                        )
                    }
                }
                OutlinedTextField(
                    value = editedValue,
                    onValueChange = { editedValue = it },
                    visualTransformation = syntaxVisual,
                    textStyle = LocalTextStyle.current.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    ),
                    modifier = Modifier.weight(1f).fillMaxHeight()
                )
            }
        }
        return
    }

    var showNewFileDialog by remember { mutableStateOf(false) }
    var newFileName by remember { mutableStateOf("") }
    var showGitHubDialog by remember { mutableStateOf(false) }
    var githubUrl by remember { mutableStateOf("") }

    if (showGitHubDialog) {
        AlertDialog(
            onDismissRequest = { showGitHubDialog = false },
            title = { Text("Импорт с GitHub") },
            text = {
                OutlinedTextField(
                    value = githubUrl,
                    onValueChange = { githubUrl = it },
                    label = { Text("https://github.com/user/repo") },
                    singleLine = true
                )
            },
            confirmButton = {
                Button(onClick = {
                    if (githubUrl.isNotBlank()) {
                        onImportGitHub(githubUrl.trim())
                        githubUrl = ""
                        showGitHubDialog = false
                    }
                }) { Text("Скачать") }
            },
            dismissButton = {
                TextButton(onClick = { showGitHubDialog = false }) { Text("Отмена") }
            }
        )
    }

    if (showNewFileDialog) {
        AlertDialog(
            onDismissRequest = { showNewFileDialog = false },
            title = { Text("Новый файл") },
            text = {
                OutlinedTextField(
                    value = newFileName,
                    onValueChange = { newFileName = it },
                    label = { Text("Путь/имя (например, index.html)") },
                    singleLine = true
                )
            },
            confirmButton = {
                Button(onClick = {
                    if (newFileName.isNotBlank()) {
                        onCreateFile(newFileName.trim())
                        newFileName = ""
                        showNewFileDialog = false
                    }
                }) { Text("Создать") }
            },
            dismissButton = {
                TextButton(onClick = { showNewFileDialog = false }) { Text("Отмена") }
            }
        )
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Файлы", fontWeight = FontWeight.SemiBold)
            Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(onClick = { onLaunchWeb("index.html") }) { Text("▶ Web") }
                TextButton(onClick = { showGitHubDialog = true }, enabled = !state.isImportingRepo) { Text("GitHub") }
                TextButton(onClick = { showNewFileDialog = true }) { Text("+ Файл") }
                TextButton(onClick = onAddExtraFolder) { Text("+ Папка") }
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Default.Refresh, contentDescription = "Обновить")
                }
            }
        }
        if (state.fileEditorStatus.isNotBlank()) {
            Text(
                text = state.fileEditorStatus,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
            )
        }
        if (state.extraFolders.isNotEmpty()) {
            Text(
                text = "Доп. папки: " + state.extraFolders.joinToString(", ") { "@${it.alias} (${it.name})" },
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            itemsIndexed(state.files, key = { idx, f -> "${f.isDirectory}:${f.relativePath}_$idx" }) { _, item ->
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
    onCheckKey: (String, String, LlmProvider?, String, String) -> Unit,
    onSave: (AppSettings) -> Unit,
    onSaveProfile: (String) -> Unit,
    onSelectProfile: (String) -> Unit,
    onDeleteProfile: (String) -> Unit,
    onToggleAutoFallback: (Boolean) -> Unit
) {
    var apiKey by remember(state.settings) { mutableStateOf(state.settings.apiKey) }
    var customUrl by remember(state.settings) { mutableStateOf(state.settings.customBaseUrl) }
    var cfAccountId by remember(state.settings) { mutableStateOf(state.settings.cloudflareAccountId) }
    var cfGatewayId by remember(state.settings) { mutableStateOf(state.settings.cloudflareGatewayId) }
    var selectedProviderOverride by remember(state.settings.provider) {
        mutableStateOf(
            if (state.settings.provider == LlmProvider.CLOUDFLARE_WORKERS_AI ||
                state.settings.provider == LlmProvider.CLOUDFLARE_AI_GATEWAY
            ) state.settings.provider else null
        )
    }
    var selectedModel by remember(state.settings) { mutableStateOf(state.settings.modelName) }
    var autoApprove by remember(state.settings) { mutableStateOf(state.settings.autoApproveWrites) }
    var showThoughts by remember(state.settings) { mutableStateOf(state.settings.showThoughts) }
    var maxSteps by remember(state.settings) { mutableStateOf(state.settings.maxSteps.toString()) }
    var dropdownExpanded by remember { mutableStateOf(false) }
    var savedBanner by remember { mutableStateOf(false) }
    var showCfIdDialog by remember(state.needsCloudflareAccountId, state.needsCloudflareGatewayId) {
        mutableStateOf(state.needsCloudflareAccountId || state.needsCloudflareGatewayId)
    }

    val isCloudflareActive = selectedProviderOverride == LlmProvider.CLOUDFLARE_WORKERS_AI ||
        selectedProviderOverride == LlmProvider.CLOUDFLARE_AI_GATEWAY ||
        state.settings.provider == LlmProvider.CLOUDFLARE_WORKERS_AI ||
        state.settings.provider == LlmProvider.CLOUDFLARE_AI_GATEWAY ||
        customUrl.contains("cloudflare.com", ignoreCase = true) ||
        state.needsCloudflareAccountId ||
        state.needsCloudflareGatewayId

    val isCloudflareGateway = selectedProviderOverride == LlmProvider.CLOUDFLARE_AI_GATEWAY ||
        state.settings.provider == LlmProvider.CLOUDFLARE_AI_GATEWAY ||
        customUrl.contains("gateway.ai.cloudflare.com", ignoreCase = true) ||
        state.needsCloudflareGatewayId

    if (showCfIdDialog) {
        AlertDialog(
            onDismissRequest = { showCfIdDialog = false },
            title = { Text("Требуется Cloudflare ID") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Обнаружен Cloudflare API. Укажите Account ID${if (isCloudflareGateway) " и Gateway ID" else ""} для подключения:",
                        fontSize = 13.sp
                    )
                    OutlinedTextField(
                        value = cfAccountId,
                        onValueChange = { cfAccountId = it },
                        label = { Text("Cloudflare Account ID") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (isCloudflareGateway) {
                        OutlinedTextField(
                            value = cfGatewayId,
                            onValueChange = { cfGatewayId = it },
                            label = { Text("Cloudflare Gateway ID") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    showCfIdDialog = false
                    val prov = selectedProviderOverride ?: if (isCloudflareGateway) LlmProvider.CLOUDFLARE_AI_GATEWAY else LlmProvider.CLOUDFLARE_WORKERS_AI
                    onCheckKey(apiKey, customUrl, prov, cfAccountId, cfGatewayId)
                }) { Text("Применить") }
            },
            dismissButton = {
                TextButton(onClick = { showCfIdDialog = false }) { Text("Позже") }
            }
        )
    }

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
            label = { Text("API Key (Gemini / OpenAI / Cloudflare / Groq / OpenRouter / NVIDIA)") },
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )

        OutlinedTextField(
            value = customUrl,
            onValueChange = { customUrl = it; savedBanner = false },
            label = { Text("Custom Base URL (необязательно, например Ollama или Cloudflare)") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = selectedProviderOverride == null,
                onClick = { selectedProviderOverride = null; savedBanner = false },
                label = { Text("Авто-определение") }
            )
            FilterChip(
                selected = selectedProviderOverride == LlmProvider.CLOUDFLARE_WORKERS_AI,
                onClick = { selectedProviderOverride = LlmProvider.CLOUDFLARE_WORKERS_AI; savedBanner = false },
                label = { Text("Cloudflare Workers AI") }
            )
            FilterChip(
                selected = selectedProviderOverride == LlmProvider.CLOUDFLARE_AI_GATEWAY,
                onClick = { selectedProviderOverride = LlmProvider.CLOUDFLARE_AI_GATEWAY; savedBanner = false },
                label = { Text("Cloudflare AI API") }
            )
        }

        if (isCloudflareActive) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = if (cfAccountId.isBlank()) {
                            "Обнаружен Cloudflare API — введите Account ID"
                        } else {
                            "Настройки Cloudflare"
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (cfAccountId.isBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                    )
                    OutlinedTextField(
                        value = cfAccountId,
                        onValueChange = { cfAccountId = it; savedBanner = false },
                        label = { Text("Cloudflare Account ID") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    if (isCloudflareGateway) {
                        OutlinedTextField(
                            value = cfGatewayId,
                            onValueChange = { cfGatewayId = it; savedBanner = false },
                            label = { Text("Cloudflare Gateway ID") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                    }
                }
            }
        }

        OutlinedButton(
            onClick = { onCheckKey(apiKey, customUrl, selectedProviderOverride, cfAccountId, cfGatewayId) },
            enabled = !state.isCheckingKey,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                if (state.isCheckingKey) "Определение сервиса..."
                else if (apiKey.isBlank() && customUrl.isBlank() && selectedProviderOverride == null) "Использовать OpenCode Free (без ключа)"
                else "Определить сервис и загрузить модели"
            )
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
                label = { Text("Модель (${state.settings.provider.displayName})") },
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
                Text("Автоматически менять файлы без паузы", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                Text("Сворачиваемый блок рассуждений", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = showThoughts, onCheckedChange = { showThoughts = it; savedBanner = false })
        }

        Button(
            onClick = {
                val cleanKey = apiKey.trim()
                val cleanUrl = customUrl.trim()
                val cleanAcc = cfAccountId.trim()
                val cleanGw = cfGatewayId.trim()
                val targetProv = selectedProviderOverride ?: state.settings.provider
                val keyOrUrlChanged = cleanKey != state.settings.apiKey ||
                    cleanUrl != state.settings.customBaseUrl ||
                    cleanAcc != state.settings.cloudflareAccountId ||
                    cleanGw != state.settings.cloudflareGatewayId ||
                    selectedProviderOverride != null
                onSave(
                    state.settings.copy(
                        apiKey = cleanKey,
                        customBaseUrl = cleanUrl,
                        cloudflareAccountId = cleanAcc,
                        cloudflareGatewayId = cleanGw,
                        provider = targetProv,
                        modelName = selectedModel.trim().ifEmpty { "gemini-4-hydrogen" },
                        autoApproveWrites = autoApprove,
                        showThoughts = showThoughts,
                        maxSteps = maxSteps.toIntOrNull()?.coerceIn(1, 50) ?: 15
                    )
                )
                if (keyOrUrlChanged) {
                    onCheckKey(cleanKey, cleanUrl, selectedProviderOverride, cleanAcc, cleanGw)
                }
                savedBanner = true
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Сохранить настройки")
        }

        if (savedBanner) {
            Text("Настройки сохранены.", color = NeonGreen, fontSize = 13.sp)
        }

        HorizontalDivider()

        var showProfileDialog by remember { mutableStateOf(false) }
        var profileNameInput by remember { mutableStateOf("") }
        if (showProfileDialog) {
            AlertDialog(
                onDismissRequest = { showProfileDialog = false },
                title = { Text("Сохранить профиль API") },
                text = {
                    OutlinedTextField(
                        value = profileNameInput,
                        onValueChange = { profileNameInput = it },
                        label = { Text("Название (напр. OpenRouter Free)") },
                        singleLine = true
                    )
                },
                confirmButton = {
                    Button(onClick = {
                        onSaveProfile(profileNameInput)
                        profileNameInput = ""
                        showProfileDialog = false
                    }) { Text("Сохранить") }
                },
                dismissButton = {
                    TextButton(onClick = { showProfileDialog = false }) { Text("Отмена") }
                }
            )
        }

        Text("Профили API и авто-фоллбэк при 429", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Авто-переключение при лимите 429", fontWeight = FontWeight.Medium)
                Text("Пробовать другой сохранённый профиль при ошибке 429", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = state.autoFallback429, onCheckedChange = onToggleAutoFallback)
        }

        OutlinedButton(
            onClick = { showProfileDialog = true },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("+ Сохранить текущий ключ как профиль")
        }

        if (state.apiProfiles.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                state.apiProfiles.forEach { profile ->
                    val isCurrent = profile.apiKey == state.settings.apiKey && profile.provider == state.settings.provider
                    InputChip(
                        selected = isCurrent,
                        onClick = { onSelectProfile(profile.id) },
                        label = { Text("${profile.name} (${profile.modelName.take(18)})", fontSize = 12.sp) },
                        trailingIcon = {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Удалить",
                                modifier = Modifier.size(15.dp).clickable { onDeleteProfile(profile.id) }
                            )
                        }
                    )
                }
            }
        }
    }
}

private class CodeSyntaxTransformation : VisualTransformation {
    private val keywordRegex = Regex("\\b(fun|val|var|class|object|interface|import|package|if|else|for|while|when|return|true|false|null|function|const|let|async|await|public|private|override|suspend|data|enum)\\b")
    private val q = '"'
    private val stringRegex = Regex("($q[^$q\n]*$q|'[^'\n]*')")
    private val commentRegex = Regex("//[^\n]*")
    private val numberRegex = Regex("\\b[0-9]+(\\.[0-9]+)?\\b")

    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        if (raw.length > 12_000) {
            return TransformedText(text, OffsetMapping.Identity)
        }
        val annotated = buildAnnotatedString {
            append(raw)
            numberRegex.findAll(raw).forEach { m ->
                addStyle(SpanStyle(color = Color(0xFFF78C6C)), m.range.first, m.range.last + 1)
            }
            keywordRegex.findAll(raw).forEach { m ->
                addStyle(SpanStyle(color = Color(0xFFC792EA), fontWeight = FontWeight.SemiBold), m.range.first, m.range.last + 1)
            }
            stringRegex.findAll(raw).forEach { m ->
                addStyle(SpanStyle(color = Color(0xFFC3E88D)), m.range.first, m.range.last + 1)
            }
            commentRegex.findAll(raw).forEach { m ->
                addStyle(SpanStyle(color = Color(0xFF6A737D)), m.range.first, m.range.last + 1)
            }
        }
        return TransformedText(annotated, OffsetMapping.Identity)
    }
}
