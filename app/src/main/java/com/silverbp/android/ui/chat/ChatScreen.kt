package com.silverbp.android.ui.chat

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.PersistableBundle
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MonitorWeight
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.KeyboardVoice
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.chat.ChatMessage
import com.silverbp.android.chat.ChatModelAction
import com.silverbp.android.chat.HealthCategory
import com.silverbp.android.chat.HealthContextScope
import com.silverbp.android.recognition.ModelLoadPhase
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.recognition.decodeFileWithExif
import com.silverbp.android.recognition.decodeUriWithExif
import com.silverbp.android.ui.components.ModelLoadBanner
import com.silverbp.android.ui.theme.AppSpacing
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch

@Composable
fun ChatScreen(
    onBack: () -> Unit,
    onProviders: (RecognitionBackend?) -> Unit,
    onVoiceCoach: (() -> Unit)?,
    vm: ChatViewModel = viewModel(),
) {
    val state by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val input = state.draft
    var showAttachSheet by remember { mutableStateOf(false) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)

    val gallery = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val bmp = decodeUri(context, uri)
                if (bmp != null) vm.persistAndStageBitmap(context, bmp)
            }
        }
    }
    val camera = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicturePreview()
    ) { bmp: Bitmap? ->
        if (bmp != null) {
            scope.launch { vm.persistAndStageBitmap(context, bmp) }
        }
    }
    // 相機需要 CAMERA 權限,未授權就啟動 TakePicturePreview 會擲出 SecurityException。
    val cameraDeniedMsg = stringResource(R.string.camera_permission_denied)
    val cameraPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            camera.launch(null)
        } else {
            scope.launch { snackbarHostState.showSnackbar(cameraDeniedMsg) }
        }
    }

    val voiceLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val text = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                .orEmpty()
            if (text.isNotBlank()) {
                vm.editDraft(if (input.isBlank()) text else "$input $text")
            }
        }
    }
    val micPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) launchVoice(context, voiceLauncher::launch)
    }

    LaunchedEffect(state.errorMessage) {
        val msg = state.errorMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        vm.dismissError()
    }

    val focus = LocalFocusManager.current
    state.review?.let { review ->
        LaunchedEffect(review) { focus.clearFocus() }
        HealthContextReviewSheet(
            scope = HealthContextScope.Chat,
            backend = review.backend,
            initialPolicy = review.defaults,
            onDismiss = vm::dismissReview,
            onConfirm = vm::confirmReview,
            source = review,
            onSendWithoutContext = vm::sendWithoutContext,
            send = review.sending,
        )
    }

    var expanded by remember { mutableStateOf(false) }
    var openGeneration by remember { mutableIntStateOf(0) }
    val colors = hudColors()
    val directory = state.models
    val active = directory?.active
    val categoryCount = (state.sendingPolicy ?: state.policy).enabledCategories.size
    val openGallery = {
        if (vm.canAttachImage()) gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }
    LifecycleResumeEffect(vm) {
        vm.refreshModels()
        onPauseOrDispose { expanded = false }
    }

    if (showAttachSheet) {
        ModalBottomSheet(onDismissRequest = { showAttachSheet = false }, sheetState = sheetState) {
            Column(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState())) {
                AttachmentItem(R.string.chat_attach_camera, Icons.Filled.PhotoCamera) {
                    showAttachSheet = false
                    if (vm.canAttachImage()) {
                        val granted = ContextCompat.checkSelfPermission(
                            context, Manifest.permission.CAMERA,
                        ) == PackageManager.PERMISSION_GRANTED
                        if (granted) camera.launch(null) else cameraPermission.launch(Manifest.permission.CAMERA)
                    }
                }
                AttachmentItem(R.string.chat_attach_gallery, Icons.Outlined.Image) {
                    showAttachSheet = false
                    openGallery()
                }
                // Android dictation only edits the draft. Realtime voice belongs to AI Coach.
                AttachmentItem(R.string.a11y_voice_input, Icons.Outlined.KeyboardVoice) {
                    showAttachSheet = false
                    val granted = ContextCompat.checkSelfPermission(
                        context, Manifest.permission.RECORD_AUDIO,
                    ) == PackageManager.PERMISSION_GRANTED
                    if (granted) launchVoice(context, voiceLauncher::launch)
                    else micPermission.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
        }
    }

    ChatSessionsDrawer(
        sessions = state.sessions,
        activeSessionId = state.sessionId,
        drawerState = drawerState,
        onNewSession = {
            vm.newSession()
            scope.launch { drawerState.close() }
        },
        onSelectSession = { id ->
            vm.switchTo(id)
            scope.launch { drawerState.close() }
        },
        onRenameSession = vm::renameSession,
        onDeleteSession = vm::deleteSession,
    ) {
        Column(
            Modifier.fillMaxSize().background(colors.space).statusBarsPadding()
                .navigationBarsPadding().imePadding().hudSky(colors),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                Column(Modifier.fillMaxSize().then(if (expanded) Modifier.blur(1.dp).clearAndSetSemantics {} else Modifier)) {
                    ChatToolbar(
                        onBack = onBack, onHistory = { scope.launch { drawerState.open() } },
                        onNew = vm::newSession, onSettings = { onProviders(null) },
                        onReview = vm::openReview, categoryCount = categoryCount,
                        cloud = (state.sendingBackend ?: state.backend).isCloud,
                        enabled = directory != null && !state.isGenerating && !state.switchingModel && !state.savingPolicy,
                    )
                    if (active != null && active.action != ChatModelAction.Select) {
                        // A persistent gate survives dismissal, rotation, key changes and app restarts.
                        val reason = if (active.available) R.string.hud_confirm else active.unavailableReason
                        Text(
                            stringResource(reason) + "  ·  " + stringResource(R.string.hud_settings) + " ›",
                            color = colors.amber, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().hudPanel(colors, HudPanel.Shortcut)
                                .clickable(role = Role.Button) { onProviders(active.model.backend) }
                                .heightIn(min = 48.dp).wrapContentHeight().padding(8.dp),
                        )
                    } else if (!state.backend.isCloud && state.modelPhase != ModelLoadPhase.Ready) {
                        ModelLoadBanner(phase = state.modelPhase)
                    }
                    ChatMessageList(state, onSuggestion = vm::editDraft, modifier = Modifier.weight(1f).fillMaxWidth())
                }
                if (directory != null) {
                    val reduce = reducePickerMotion()
                    val origin = TransformOrigin(.24f, 1f)
                    val appear = fadeIn(tween<Float>(125))
                    val disappear = fadeOut(tween<Float>(155))
                    androidx.compose.animation.AnimatedVisibility(expanded, Modifier.matchParentSize(), enter = appear, exit = disappear) {
                        Box(Modifier.fillMaxSize().background(colors.dim)
                            .clickable(remember { MutableInteractionSource() }, indication = null,
                                onClickLabel = stringResource(R.string.hud_dismiss)) { expanded = false })
                    }
                    androidx.compose.animation.AnimatedVisibility(
                        expanded, Modifier.align(Alignment.BottomCenter),
                        enter = if (reduce) appear else appear + scaleIn(
                            spring(dampingRatio = .76f, stiffness = 380f), initialScale = .13f, transformOrigin = origin,
                        ),
                        exit = if (reduce) disappear else disappear + scaleOut(
                            tween(190), targetScale = .13f, transformOrigin = origin,
                        ),
                    ) {
                        ChatModelPicker(
                            directory, categoryCount,
                            onSelect = { model, effort ->
                                expanded = false
                                if (vm.selectModel(model, effort) == ChatModelAction.OpenSettings) onProviders(model.backend)
                            },
                            onEffortChange = vm::setModelEffort,
                            onRefresh = vm::refreshModels,
                            onManage = { expanded = false; onProviders(null) },
                            onDismiss = { expanded = false },
                            openGeneration = openGeneration,
                            effortSyncNonce = state.effortSyncNonce,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        )
                    }
                }
                SnackbarHost(snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter))
            }
            ChatInputBar(
                state, expanded, onInputChange = vm::editDraft, onClearImage = vm::clearStagedImage,
                onAttach = { showAttachSheet = true }, onGallery = openGallery, onVoiceCoach = onVoiceCoach,
                onToggle = {
                    focus.clearFocus()
                    if (!expanded) {
                        openGeneration++
                        vm.refreshModels()
                    }
                    expanded = !expanded
                },
                onSend = { vm.send(input) }, onCancel = vm::cancelGeneration,
            )
        }
    }
}

@Composable
private fun AttachmentItem(label: Int, icon: ImageVector, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(stringResource(label)) }, leadingContent = { Icon(icon, null) },
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick).heightIn(min = 52.dp),
    )
}

@Composable
private fun ChatToolbar(
    onBack: () -> Unit,
    onHistory: () -> Unit,
    onNew: () -> Unit,
    onSettings: () -> Unit,
    onReview: () -> Unit,
    categoryCount: Int,
    cloud: Boolean,
    enabled: Boolean,
) {
    val colors = hudColors()
    val route = stringResource(if (cloud) R.string.hud_byok else R.string.provider_local_short)
    Row(
        Modifier.fillMaxWidth().hudPanel(colors, HudPanel.Navbar).heightIn(min = 66.dp)
            .padding(start = 4.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.a11y_back),
                Modifier.size(29.dp), colors.text)
        }
        Column(
            Modifier.weight(1f).clickable(enabled = enabled, role = Role.Button,
                onClickLabel = stringResource(R.string.ai_data_title), onClick = onReview)
                .heightIn(min = 48.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(stringResource(R.string.hud_title), fontSize = 21.sp, lineHeight = 27.sp,
                fontWeight = FontWeight.Bold, color = colors.text)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(Icons.Outlined.VerifiedUser, null, Modifier.size(16.dp), colors.cyan)
                Text(stringResource(R.string.hud_access, categoryCount, HealthCategory.entries.size, route),
                    color = colors.ice, fontSize = 13.sp, letterSpacing = 0.sp, lineHeight = 20.sp)
            }
        }
        IconButton(onClick = onHistory, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Filled.Menu, stringResource(R.string.a11y_chat_list), tint = colors.text)
        }
        IconButton(onClick = onNew, modifier = Modifier.size(48.dp).hudPanel(colors, HudPanel.Shortcut)) {
            Icon(Icons.Outlined.Edit, stringResource(R.string.chat_new_session), tint = colors.text)
        }
        Spacer(Modifier.width(5.dp))
        IconButton(onClick = onSettings, modifier = Modifier.size(48.dp).hudPanel(colors, HudPanel.Shortcut)) {
            Icon(Icons.Outlined.Settings, stringResource(R.string.hud_manage), tint = colors.text)
        }
    }
}

@Composable
private fun ChatMessageList(state: ChatUiState, onSuggestion: (String) -> Unit, modifier: Modifier) {
    val messages = state.messages
    val listState = rememberLazyListState()
    LaunchedEffect(state.sessionId, messages.size, state.streamingText) {
        if (messages.isNotEmpty()) listState.scrollToItem(0)
    }
    LazyColumn(
        state = listState, reverseLayout = true, modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.Top),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (messages.isEmpty()) {
            item { EmptyChatHero(onSuggestion) }
        } else {
            if (!state.isGenerating && messages.last().role == ChatMessage.Role.Assistant) {
                item {
                    Row(Modifier.widthIn(max = 560.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PromptRow(R.string.hud_plan, Icons.Outlined.CalendarMonth, onSuggestion, Modifier.weight(1f))
                        PromptRow(R.string.hud_trend, Icons.Filled.BarChart, onSuggestion, Modifier.weight(1f))
                    }
                }
            }
            items(messages.asReversed(), key = { it.id }) { msg ->
                val streaming = msg.id == state.streamingAssistantId
                val text = if (streaming && state.streamingText.isNotEmpty()) state.streamingText else msg.text
                MessageBubble(msg, text, streaming)
            }
        }
        item { OrbitHeader(messages.lastOrNull()?.createdAt) }
    }
}

@Composable
private fun OrbitHeader(timestamp: Instant?) {
    val colors = hudColors()
    Row(
        Modifier.widthIn(max = 560.dp).fillMaxWidth().heightIn(min = 96.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("SILVERBP", color = colors.ice, fontFamily = FontFamily.Monospace,
            fontSize = 12.sp, letterSpacing = 1.5.sp, fontWeight = FontWeight.Bold)
        if (timestamp != null) {
            val time = timestamp.atZone(ZoneId.systemDefault())
            val today = time.toLocalDate() == java.time.LocalDate.now()
            val value = time.format(DateTimeFormatter.ofPattern(if (today) "HH:mm" else "MM/dd HH:mm"))
            Text(if (today) stringResource(R.string.hud_today, value) else value,
                color = colors.amber, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
        }
    }
}

@Composable
private fun MessageBubble(msg: ChatMessage, text: String, streaming: Boolean) {
    if (msg.role == ChatMessage.Role.System) return
    val user = msg.role == ChatMessage.Role.User
    val colors = hudColors()
    Row(
        Modifier.widthIn(max = 560.dp).fillMaxWidth(),
        horizontalArrangement = if (user) Arrangement.End else Arrangement.Start,
    ) {
        Column(
            Modifier.widthIn(max = if (user) 294.dp else 344.dp)
                .hudPanel(colors, if (user) HudPanel.Question else HudPanel.Reply)
                .padding(horizontal = 18.dp, vertical = if (user) 14.dp else 2.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (!user) {
                val clipboard = LocalClipboard.current
                val scope = rememberCoroutineScope()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(26.dp), colors.cyan)
                    Text(stringResource(R.string.hud_title), color = colors.ice, fontSize = 17.sp,
                        fontWeight = FontWeight.Bold)
                    Spacer(Modifier.weight(1f).height(1.dp).background(
                        Brush.horizontalGradient(listOf(colors.cyan.copy(.4f), colors.rule, colors.amber.copy(.4f)))))
                    IconButton(onClick = {
                        val clip = ClipData.newPlainText("SilverBP", text)
                        clip.description.extras = PersistableBundle().apply {
                            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                        }
                        scope.launch { clipboard.setClipEntry(ClipEntry(clip)) }
                    }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Outlined.ContentCopy, stringResource(R.string.hud_copy), Modifier.size(20.dp), colors.ice)
                    }
                }
            }
            msg.imagePath?.let { path ->
                remember(path) { decodeFileWithExif(File(path), maxDim = CHAT_THUMBNAIL_MAX_DIM) }?.let {
                    Image(bitmap = it.asImageBitmap(), contentDescription = stringResource(R.string.chat_image_attached),
                        contentScale = ContentScale.Crop, modifier = Modifier.size(180.dp).clip(RoundedCornerShape(12.dp)))
                }
            }
            if (text.isNotEmpty() || streaming) {
                val highlighted = remember(text, streaming, colors, user) {
                    buildAnnotatedString {
                        append(text)
                        if (streaming) append('…')
                        val emphasis = SpanStyle(if (user) colors.ice else colors.amber, fontWeight = FontWeight.Bold)
                        measurements.findAll(text).forEach { addStyle(emphasis, it.range.first, it.range.last + 1) }
                    }
                }
                SelectionContainer {
                    Text(highlighted, color = colors.text, fontSize = 18.sp, lineHeight = 28.sp, letterSpacing = .1.sp)
                }
            }
            if (!user) {
                HorizontalDivider(Modifier.padding(top = 6.dp), color = colors.rule)
                Row(Modifier.heightIn(min = 38.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Outlined.Info, null, Modifier.size(17.dp), colors.ice)
                    Text(stringResource(R.string.hud_safety), color = colors.muted, fontSize = 14.sp, lineHeight = 21.sp)
                }
            }
        }
    }
}

private val measurements = Regex("[0-9]+(?:[./][0-9]+)*(?: ?(?:mmHg|kg|%))?")

@Composable
private fun EmptyChatHero(onSuggestion: (String) -> Unit) {
    val colors = hudColors()
    Column(
        Modifier.widthIn(max = 520.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.chat_empty_title), color = colors.text, fontSize = 24.sp,
            fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Text(stringResource(R.string.chat_empty_subtitle), modifier = Modifier.padding(bottom = 8.dp),
            color = colors.muted, fontSize = 18.sp, lineHeight = 28.sp, textAlign = TextAlign.Center)
        PromptRow(R.string.chat_suggestion_latest, Icons.Filled.Favorite, onSuggestion)
        PromptRow(R.string.chat_suggestion_weekly_avg, Icons.Filled.BarChart, onSuggestion)
        PromptRow(R.string.chat_suggestion_last_exercise, Icons.AutoMirrored.Filled.DirectionsRun, onSuggestion)
        PromptRow(R.string.chat_suggestion_weight, Icons.Filled.MonitorWeight, onSuggestion)
    }
}

@Composable
private fun PromptRow(prompt: Int, icon: ImageVector, onSuggestion: (String) -> Unit, modifier: Modifier = Modifier) {
    val colors = hudColors()
    val text = stringResource(prompt)
    Row(
        modifier.fillMaxWidth().hudPanel(colors, HudPanel.Shortcut).clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button) { onSuggestion(text) }.heightIn(min = 50.dp).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Icon(icon, null, Modifier.size(20.dp), colors.cyan)
        Text(text, color = colors.ice, fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ChatInputBar(
    state: ChatUiState,
    expanded: Boolean,
    onInputChange: (String) -> Unit,
    onClearImage: () -> Unit,
    onAttach: () -> Unit,
    onGallery: () -> Unit,
    onVoiceCoach: (() -> Unit)?,
    onToggle: () -> Unit,
    onSend: () -> Unit,
    onCancel: () -> Unit,
) {
    val colors = hudColors()
    Column(
        Modifier.widthIn(max = 620.dp).fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)
            .hudPanel(colors, HudPanel.Composer).padding(horizontal = 8.dp, vertical = 10.dp),
    ) {
        if (!expanded) state.stagedImagePath?.let { path ->
            StagedImageStrip(path, onClearImage)
            if (!state.backend.supportsImages) {
                Text(stringResource(R.string.photo_image_provider_required), color = colors.amber, fontSize = 14.sp)
            }
        }
        BasicTextField(
            value = state.draft, onValueChange = onInputChange, enabled = !expanded,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.text, fontSize = 18.sp, lineHeight = 27.sp),
            cursorBrush = SolidColor(colors.cyan), maxLines = if (expanded) 1 else 4,
            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
            decorationBox = { inner ->
                Box(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), contentAlignment = Alignment.CenterStart) {
                    if (state.draft.isEmpty()) Text(stringResource(R.string.hud_prompt),
                        color = colors.muted, fontSize = 17.sp, lineHeight = 25.sp)
                    inner()
                }
            },
        )
        Spacer(Modifier.height(6.dp))
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // The attachment menu always offers gallery. Keep at least 180dp for the model pill.
            val controlsWidth = if (onVoiceCoach != null) 144.dp else 96.dp
            val showGallery = maxWidth - controlsWidth >= 180.dp + 48.dp && LocalDensity.current.fontScale <= 1.1f
            val pillWidth = maxWidth - controlsWidth - (if (showGallery) 48.dp else 0.dp)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                ModelPill(
                    state.models?.active, expanded,
                    enabled = state.models != null && !state.isGenerating && !state.switchingModel && !state.savingPolicy,
                    compact = pillWidth < 200.dp,
                    onToggle = onToggle, modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onAttach, enabled = !expanded, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Filled.AttachFile, stringResource(R.string.a11y_attach), Modifier.rotate(35f), colors.ice)
                }
                if (showGallery) IconButton(onClick = onGallery, enabled = !expanded, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Outlined.Image, stringResource(R.string.chat_attach_gallery), tint = colors.ice)
                }
                if (onVoiceCoach != null) {
                    IconButton(
                        onClick = onVoiceCoach, enabled = !expanded, shape = RectangleShape,
                        modifier = Modifier.size(48.dp).alpha(if (expanded) .63f else 1f),
                    ) {
                        Icon(Icons.Filled.GraphicEq, stringResource(R.string.voice_coach),
                            Modifier.size(42.dp).hudPanel(colors, HudPanel.Voice).padding(7.dp), colors.amber)
                    }
                }
                val cancel = state.isGenerating
                val enabled = !expanded && (cancel || (state.models != null && state.canSend(state.draft)))
                IconButton(
                    onClick = if (cancel) onCancel else onSend, enabled = enabled,
                    modifier = Modifier.size(48.dp).alpha(if (enabled) 1f else .63f).hudPanel(colors, HudPanel.Send),
                ) {
                    Icon(if (cancel) Icons.Filled.Close else Icons.Filled.ArrowUpward,
                        stringResource(if (cancel) R.string.a11y_cancel else R.string.a11y_send), tint = colors.onAccent)
                }
            }
        }
    }
}

@Composable
private fun StagedImageStrip(path: String, onClear: () -> Unit) {
    val bmp = remember(path) {
        decodeFileWithExif(File(path), maxDim = CHAT_THUMBNAIL_MAX_DIM)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        bmp?.let {
            androidx.compose.foundation.Image(
                bitmap = it.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(56.dp)
                    // Same rounded-tile idiom the message-bubble thumbnail uses.
                    .clip(RoundedCornerShape(AppSpacing.itemGap + AppSpacing.tight))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            )
        }
        Spacer(Modifier.size(8.dp))
        Text(
            stringResource(R.string.chat_image_attached),
            style = MaterialTheme.typography.bodySmall,
            color = hudColors().muted,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onClear) {
            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.a11y_remove_image))
        }
    }
}

private fun launchVoice(context: Context, launch: (Intent) -> Unit) {
    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(
            RecognizerIntent.EXTRA_LANGUAGE_MODEL,
            RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
        )
        // Voice recognition language follows the active app locale so the
        // ASR engine returns text in the user's language.
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        putExtra(RecognizerIntent.EXTRA_PROMPT, context.getString(R.string.chat_voice_prompt))
    }
    runCatching { launch(intent) }
        .onFailure {
            android.util.Log.w("ChatScreen", "voice intent failed")
        }
}

private fun decodeUri(context: Context, uri: Uri): Bitmap? =
    decodeUriWithExif(context, uri, maxDim = CHAT_ATTACHMENT_MAX_DIM)

private const val CHAT_ATTACHMENT_MAX_DIM = 1536
private const val CHAT_THUMBNAIL_MAX_DIM = 512
