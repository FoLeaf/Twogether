package app.couplespace.twogether

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal const val OpenLatestChat = "latest"

@Composable
internal fun ChatScreen(repo: CoupleRepository, location: LiveLocation, data: ScreenData, visible: Boolean, glassEnabled: Boolean,
                        targetId: String?, moodReply: String?, consumeReply: () -> Unit, onHug: (String) -> Unit,
                        openPeriod: (String, String, String?) -> Unit, onTargetShown: () -> Unit) {
    val session = data.session ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val history = data.items("messages")
    val byId = remember(history) { history.associateBy { it.id } }
    val messages = remember(history, data.pending) { (history + data.pending.filterNot { it.id in byId }).asReversed() }
    val lines = remember(messages) { chatLines(messages) }
    val receipts = data.items("receipts")
    val read = remember(receipts, session.id) { receipts.filter { it.optString("owner") != session.id }.mapTo(HashSet()) { it.optString("message") } }
    val alreadyRead = remember(receipts, session.id) { receipts.filter { it.optString("owner") == session.id }.mapTo(HashSet()) { it.optString("message") } }
    val list = rememberLazyListState()
    val latest = messages.firstOrNull()
    var lastAnimated by rememberSaveable(session.id) { mutableStateOf(latest?.id) }
    LaunchedEffect(latest?.id, targetId, visible) {
        if (visible && latest != null) {
            val fresh = latest.id != lastAnimated || latest.id == targetId
            if (fresh && (latest.optString("kind") == "text" || latest.optString("desktopTarget") == "hug") && !latest.optBoolean("recalled") &&
                isGardenHug(latest.optString("body"))) onHug(latest.id)
            lastAnimated = latest.id
        }
    }
    var body by rememberSaveable { mutableStateOf("") }
    var quote by rememberSaveable { mutableStateOf("") }
    var letter by remember { mutableStateOf<String?>(null) }
    var bottomCursor by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var recall by remember { mutableStateOf<String?>(null) }
    var imageId by remember { mutableStateOf<String?>(null) }
    var imageDraft by remember { mutableStateOf<Uri?>(null) }
    var previewError by remember { mutableStateOf("") }
    var highlightedId by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf<ChatMenuAnchor?>(null) }
    var keeping by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var recording by remember { mutableStateOf<VoiceCapture?>(null) }
    var holding by remember { mutableStateOf(false) }
    var cancelHold by remember { mutableStateOf(false) }
    var permissionFromHold by rememberSaveable { mutableStateOf(false) }
    var recordRequested by rememberSaveable { mutableStateOf(false) }
    val reactionEdits = remember { mutableStateMapOf<String, String>() }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var focusRequest by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    var composerHeight by remember { mutableIntStateOf(0) }
    val topInset = LocalTopClearance.current + 6.dp
    val bottomClearance = LocalBottomClearance.current
    val messageInset = with(density) { composerHeight.toDp() }.coerceAtLeast(64.dp) + bottomClearance
    val bottomThreshold = with(density) { 24.dp.roundToPx() }
    val atBottom by remember(list, bottomThreshold) {
        derivedStateOf { list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset <= bottomThreshold }
    }
    val activeRecorder by rememberUpdatedState(recording)
    DisposableEffect(Unit) { onDispose { activeRecorder?.finish(false) } }
    LaunchedEffect(visible) {
        if (!visible) {
            menu = null
            if (recording != null) error = "录音已取消"
            recording?.finish(false)
            recording = null
            holding = false
            cancelHold = false
        }
    }
    LaunchedEffect(error) {
        if (error.isNotBlank()) {
            delay(5000)
            error = ""
        }
    }
    LaunchedEffect(focusRequest) {
        if (focusRequest != 0) {
            withFrameNanos { }
            if (recording == null) {
                focus.requestFocus()
                keyboard?.show()
            }
        }
    }

    LaunchedEffect(moodReply, visible) {
        if (visible && moodReply != null) {
            quote = ""
            letter = moodReply
            consumeReply()
            if (recording == null) focusRequest++
        }
    }
    fun replyTo(id: String) {
        letter = null
        quote = id
        focusRequest++
    }

    fun queue(kind: String, text: String = "", attachment: Attachment? = null, image: Uri? = null) {
        if (sending) return
        val reply = quote
        sending = true
        scope.launch {
            var file = attachment
            var queued = false
            try {
                val failure = attempt("发送失败，请重试") {
                    file = file ?: image?.let { repo.stage(it) }
                    withContext(NonCancellable) {
                        repo.enqueue(kind, text, reply, file)
                        queued = true
                    }
                    if (kind == "text" && body.trim() == text) body = ""
                    if (quote == reply) quote = ""
                    if (kind == "text") letter = null
                    if (image != null) imageDraft = null
                    list.requestScrollToItem(0)
                }.orEmpty()
                if (image == null) error = failure else previewError = failure
            } finally {
                if (!queued) file?.file?.delete()
                sending = false
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            previewError = ""
            imageDraft = uri
        }
    }
    fun chooseImage() = picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))

    // Keep the editor's hold gesture and the separate microphone path on the same capture lifecycle.
    fun startVoice(): Boolean {
        if (!visible || sending || recording != null) return false
        try {
            recording = VoiceCapture(context, repo.voiceFile())
            error = ""
            return true
        } catch (_: RuntimeException) {
        } catch (_: java.io.IOException) {
        }
        error = "无法开始录音"
        return false
    }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        when {
            !allowed -> error = "录音需要麦克风权限"
            permissionFromHold -> error = "再次长按输入框录音"
            else -> recordRequested = true
        }
    }
    fun requestRecording(hold: Boolean): Boolean {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permissionFromHold = hold
            microphone.launch(Manifest.permission.RECORD_AUDIO)
            return false
        }
        return startVoice()
    }
    fun completeRecording(send: Boolean) {
        val capture = recording ?: return
        recording = null
        holding = false
        cancelHold = false
        val voice = capture.finish(send)
        if (voice != null) queue("voice", attachment = voice)
        else if (send) error = "录音过短或不可用"
    }
    LaunchedEffect(visible, recordRequested) {
        if (visible && recordRequested) { recordRequested = false; startVoice() }
    }
    BackHandler(recording != null && !holding) { completeRecording(false) }

    val followNewMessage = atBottom
    val newest = history.lastOrNull()?.cursor.orEmpty()
    LaunchedEffect(messages.firstOrNull()?.id) {
        if (targetId == null && followNewMessage && messages.isNotEmpty()) list.requestScrollToItem(0)
    }
    LaunchedEffect(atBottom, newest) {
        if (atBottom || bottomCursor.isBlank()) bottomCursor = newest
    }
    val missed = remember(bottomCursor, history, alreadyRead, session.id) {
        if (bottomCursor.isBlank()) 0 else history.asReversed().takeWhile { it.cursor > bottomCursor }.count {
            it.optString("owner") != session.id && it.id !in alreadyRead && !it.optBoolean("recalled")
        }
    }
    val targetIndex = remember(lines, targetId) { lines.indexOfFirst { it.key == targetId } }
    LaunchedEffect(targetId, targetIndex) {
        if (targetId == OpenLatestChat || targetIndex >= 0) {
            menu = null
            imageId = null
            recall = null
            if (targetId == OpenLatestChat) list.requestScrollToItem(0)
            else {
                list.scrollToItem(targetIndex)
                highlightedId = targetId
            }
            onTargetShown()
        }
    }
    LaunchedEffect(highlightedId) {
        if (highlightedId != null) {
            delay(1800)
            highlightedId = null
        }
    }
    LaunchedEffect(visible, data.connected, byId, alreadyRead, topInset, menu, imageDraft, imageId) {
        if (visible && data.connected && menu == null && imageDraft == null && imageId == null) snapshotFlow {
            val layout = list.layoutInfo
            val topPadding = with(density) { topInset.roundToPx() }
            layout.visibleItemsInfo.asSequence()
                .filter { it.offset + it.size > 0 && it.offset < layout.viewportEndOffset - topPadding }
                .mapNotNull { byId[it.key] }
                .filter { it.optString("owner") != session.id && it.id !in alreadyRead }
                .map { it.id }.toList()
        }.filter { it.isNotEmpty() }.collect { ids ->
            attempt("已读状态未能同步") { repo.markRead(ids) }
        }
    }

    fun react(message: JSONObject, emoji: String) {
        if (!message.canReact() || message.id in reactionEdits) return
        if (!data.connected) {
            error = "联网后可回应"
            return
        }
        val desired = if (message.reactions()[session.id] == emoji) "" else emoji
        reactionEdits[message.id] = desired
        scope.launch {
            try {
                error = attempt("表情回应未保存，请重试") { repo.react(message.id, desired) }.orEmpty()
            } finally {
                reactionEdits.remove(message.id)
            }
        }
    }

    val trayBackdrop = if (glassEnabled && recording != null) rememberLayerBackdrop() else null
    val source = if (trayBackdrop != null) Modifier.layerBackdrop(trayBackdrop) else Modifier
    BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
        val composerMaxHeight = (maxHeight - topInset - bottomClearance - 48.dp).coerceAtLeast(64.dp)
        val inputLines = if (maxHeight < 360.dp) 1 else 4
        val background = Brush.verticalGradient(listOf(Paper, Linen, Blush.copy(alpha = .34f).compositeOver(Linen)))
        Box(Modifier.matchParentSize().then(source).background(background)) {
            if (messages.isEmpty()) Box(Modifier.fillMaxSize().padding(top = topInset, bottom = messageInset),
                contentAlignment = Alignment.Center) {
                Text("今天，想和对方说点什么？", style = LetterStyle, color = Muted)
            } else LazyColumn(state = list, modifier = Modifier.fillMaxSize(), reverseLayout = true,
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = topInset, bottom = messageInset + 8.dp)) {
                items(lines, key = { it.key }, contentType = { if (it is ChatLine.Day) "day" else "message" }) { line ->
                    when (line) {
                        is ChatLine.Day -> ChatDayLabel(line.date)
                        is ChatLine.Message -> {
                            val message = line.record
                            val reactions = message.reactions().toMutableMap()
                            reactionEdits[message.id]?.let {
                                if (it.isEmpty()) reactions.remove(session.id) else reactions[session.id] = it
                            }
                            Box(Modifier.animateItem(
                                fadeInSpec = androidx.compose.animation.core.tween(180),
                                placementSpec = androidx.compose.animation.core.tween(210)
                            )) {
                                ChatMessage(line, repo, location, data, byId, session.id, visible, message.id in read,
                                    highlightedId == message.id, reactions,
                                    openMenu = { if (recording == null) menu = it }, reply = { if (recording == null) replyTo(message.id) },
                                    photo = { imageId = message.id }, react = { react(message, it) }, openPeriod = openPeriod,
                                    jumpTo = { id ->
                                        val index = lines.indexOfFirst { it.key == id }
                                        if (index >= 0) scope.launch {
                                            list.scrollToItem(index)
                                            highlightedId = id
                                        }
                                    }, retry = { discard -> scope.launch { repo.retry(message.id, discard) } })
                            }
                        }
                    }
                }
            }
        }
        if (!atBottom && lines.isNotEmpty() && recording == null) {
            BadgedBox(badge = { if (missed > 0) Badge(containerColor = Rose, contentColor = MaterialTheme.colorScheme.onPrimary) { Text(if (missed > 99) "99+" else "$missed") } },
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 18.dp, bottom = messageInset + 8.dp)) {
                FilledIconButton(onClick = { scope.launch { list.animateScrollToItem(0) } },
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Paper, contentColor = SelectedInk)) {
                    Icon(Icons.Default.KeyboardArrowDown, "回到最新消息")
                }
            }
        }
        Column(Modifier.align(Alignment.BottomCenter).padding(bottom = bottomClearance).fillMaxWidth()
            .onSizeChanged { composerHeight = it.height }.heightIn(max = composerMaxHeight)
            .verticalScroll(rememberScrollState(), reverseScrolling = true)
            .background(Paper, RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
            .padding(horizontal = 12.dp).padding(top = 10.dp, bottom = if (bottomClearance == 0.dp) 10.dp else 2.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (error.isNotBlank()) {
                Text(error, Modifier.fillMaxWidth().background(Paper, ControlShape).padding(8.dp),
                    color = Terracotta, style = MaterialTheme.typography.bodySmall)
            }
            val capture = recording
            if (capture != null) RecordingTray(capture, trayBackdrop, holding = holding, cancelling = cancelHold,
                cancel = { completeRecording(false) }, send = { completeRecording(true) })
            if (capture == null || holding) {
                Column(Modifier.fillMaxWidth()) {
                    letter?.let { text ->
                        Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("对方的心情 · $text", Modifier.weight(1f), maxLines = 2, color = Muted,
                                style = MaterialTheme.typography.bodySmall)
                            if (body.isEmpty()) TextButton(onClick = { body = GardenHugMessage }) {
                                Text("抱抱")
                            }
                            IconButton(onClick = { letter = null }) { Icon(Icons.Default.Close, "收起心情") }
                        }
                    }
                    if (quote.isNotBlank()) ReplyDraft(byId[quote], session.id) { quote = "" }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        IconButton(enabled = !sending && !holding, onClick = { chooseImage() }) {
                            Icon(PictureIcon, "选择图片", tint = SelectedInk)
                        }
                        BasicTextField(
                            value = body, onValueChange = { if (!holding && it.length <= 8000) body = it },
                            modifier = Modifier.weight(1f).focusRequester(focus).semantics { contentDescription = "消息" }.holdToRecord(
                                enabled = body.isEmpty() && !sending && visible,
                                start = { requestRecording(true).also { started -> holding = started; cancelHold = false } },
                                moved = { cancelHold = it },
                                finish = { send, interrupted ->
                                    if (holding) {
                                        completeRecording(send)
                                        if (interrupted) error = "录音已取消"
                                    }
                                },
                            ),
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = Ink), maxLines = inputLines,
                            cursorBrush = SolidColor(Rose),
                            decorationBox = { editor ->
                                Row(Modifier.fillMaxWidth().clip(ComposerShape)
                                    .background(Blush.copy(alpha = .55f).compositeOver(Linen)).padding(start = 16.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.weight(1f).padding(vertical = 10.dp), contentAlignment = Alignment.CenterStart) {
                                        if (body.isEmpty()) Text(if (letter == null) "写几句话…" else "写回信…", color = Muted)
                                        editor()
                                    }
                                    IconButton(enabled = !sending && !holding, onClick = { requestRecording(false) }) {
                                        Icon(MicrophoneIcon, "录音", tint = SelectedInk)
                                    }
                                }
                            },
                        )
                        AnimatedVisibility(visible = body.isNotBlank(),
                            enter = expandHorizontally(tween(160)) + fadeIn(tween(130)),
                            exit = shrinkHorizontally(tween(135)) + fadeOut(tween(100))) {
                            FilledIconButton(enabled = !sending && !holding && body.isNotBlank(),
                                onClick = { queue("text", body.trim()) }) {
                                Icon(Icons.AutoMirrored.Filled.Send, "发送消息")
                            }
                        }
                    }
                }
            }
        }
    }
    menu?.let { anchor ->
        val message = byId[anchor.id]
        if (message == null || message.optBoolean("recalled")) {
            LaunchedEffect(anchor) { menu = null }
        } else {
            val actions = buildList {
                add(ChatMenuAction("回复", ReplyIcon) { replyTo(message.id) })
                val text = message.optString("body")
                if (text.isNotBlank()) add(ChatMenuAction("复制", CopyIcon) { copyMessage(context, text) })
                if (message.canKeep(session.id)) {
                    val keep = message.optString("keptBy").isBlank()
                    add(ChatMenuAction(if (keep) "收藏" else "取消收藏", Icons.Default.Star) {
                        if (!keeping) {
                            keeping = true
                            scope.launch {
                                try {
                                    error = attempt(if (keep) "收藏失败，请重试" else "取消收藏失败，请重试") {
                                        repo.keepShare(message.id, keep)
                                    }.orEmpty()
                                } finally { keeping = false }
                            }
                        }
                    })
                }
                if (message.canRecall(session.id)) add(ChatMenuAction("撤回", Icons.Outlined.Delete, destructive = true) { recall = message.id })
            }
            ChatMessageMenu(anchor, reactionEdits[message.id] ?: message.reactions()[session.id],
                react = if (message.canReact()) ({ react(message, it) }) else null, actions = actions, dismiss = { menu = null })
        }
    }
    imageDraft?.let { uri ->
        ChatImagePreview(uri, sending, previewError, replace = { chooseImage() },
            dismiss = { if (!sending) imageDraft = null }, send = { queue("image", image = uri) })
    }
    messages.firstOrNull { it.id == imageId && !it.optBoolean("recalled") }?.let { message ->
        CloudPhotoViewer(repo,data,"messages",message,"media",0,{ imageId=null },message.optString("body").takeIf(String::isNotBlank))
    }
    recall?.let { id ->
        ConfirmDialog("撤回这条消息？", "撤回", onDismiss = { recall = null }) {
            recall = null
            scope.launch { error = attempt("撤回失败，请重试") { repo.recall(id) }.orEmpty() }
        }
    }
}

@Composable
private fun ReplyDraft(original: JSONObject?, member: String, dismiss: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.height(32.dp).width(3.dp).background(Rose, CircleShape))
        Column(Modifier.weight(1f)) {
            Text(if (original?.optString("owner") == member) "我" else "对方", color = Rose, style = MaterialTheme.typography.labelLarge)
            Text(original?.let(::chatPreview) ?: "引用的消息", maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = Ink, style = MaterialTheme.typography.bodySmall)
        }
        IconButton(onClick = dismiss) { Icon(Icons.Default.Close, "取消引用", tint = Ink) }
    }
}

@Composable
private fun ChatImagePreview(uri: Uri, sending: Boolean, error: String, replace: () -> Unit, dismiss: () -> Unit, send: () -> Unit) {
    val context = LocalContext.current
    EditorSheet("发送图片", working = sending, canSave = true, close = dismiss, closeLabel = "移除",
        saveLabel = "发送", error = error.takeIf(String::isNotBlank), save = send) {
        AsyncImage(model = remember(uri, context) { ImageRequest.Builder(context).data(uri)
            .diskCachePolicy(CachePolicy.DISABLED).build() }, contentDescription = "待发送图片",
            modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp).aspectRatio(1.1f).clip(ControlShape),
            contentScale = ContentScale.Fit)
        TextButton(onClick = replace, enabled = !sending) { Text("更换") }
    }
}

private fun copyMessage(context: Context, text: String) {
    val clip = ClipData.newPlainText("聊天消息", text)
    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}

private val ComposerShape = RoundedCornerShape(26.dp)

@Composable
private fun Modifier.holdToRecord(
    enabled: Boolean,
    start: () -> Boolean,
    moved: (Boolean) -> Unit,
    finish: (send: Boolean, interrupted: Boolean) -> Unit,
): Modifier {
    val onStart by rememberUpdatedState(start)
    val onMove by rememberUpdatedState(moved)
    val onFinish by rememberUpdatedState(finish)
    val haptics = LocalHapticFeedback.current
    val direction = LocalLayoutDirection.current
    if (!enabled) return this
    return pointerInput(direction, haptics) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val trailingWidth = 48.dp.toPx()
            val fromTrailingEdge = if (direction == LayoutDirection.Ltr) size.width - down.position.x else down.position.x
            if (fromTrailingEdge < trailingWidth) return@awaitEachGesture
            val releasedEarly = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                do {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull()
                    if (change?.id != down.id || !change.pressed) return@withTimeoutOrNull true
                    if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                        return@withTimeoutOrNull true
                    }
                } while (true)
            }
            if (releasedEarly == true || !onStart()) return@awaitEachGesture
            var finished = false
            try {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                var travelY = 0f
                do {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                    if (change.id != down.id || change.isConsumed) break
                    travelY += change.position.y - change.previousPosition.y
                    val cancelling = travelY <= -56.dp.toPx()
                    onMove(cancelling)
                    change.consume()
                    if (change.changedToUpIgnoreConsumed()) {
                        finished = true
                        onFinish(!cancelling, false)
                        break
                    }
                } while (true)
            } finally {
                if (!finished) onFinish(false, true)
            }
        }
    }
}

@Composable
private fun RecordingTray(capture: VoiceCapture, backdrop: LayerBackdrop?, holding: Boolean, cancelling: Boolean,
                          cancel: () -> Unit, send: () -> Unit) {
    var seconds by remember(capture) { mutableLongStateOf(0L) }
    var waveform by remember(capture) { mutableStateOf(List(22) { 0f }) }
    LaunchedEffect(capture) {
        val start = SystemClock.elapsedRealtime()
        while (true) {
            seconds = ((SystemClock.elapsedRealtime() - start) / 1_000).coerceAtMost(120)
            waveform = waveform.drop(1) + capture.level()
            delay(110)
        }
    }
    val fontScale = LocalDensity.current.fontScale
    val tint = if (cancelling) Terracotta.copy(alpha = 0.14f).compositeOver(Blush) else Blush
    BoxWithConstraints(Modifier.fillMaxWidth().glassSurface(backdrop, shape = Panel, tint = tint, large = true)
        .padding(horizontal = 12.dp, vertical = 10.dp)) {
        if (holding) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RecordingMeter(seconds, waveform, Modifier.fillMaxWidth(), showLabel = false,
                    waveColor = if (cancelling) Terracotta else SelectedInk)
                if (cancelling) Text("松开取消", color = Terracotta, style = MaterialTheme.typography.titleMedium)
                else FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text("松开发送", style = MaterialTheme.typography.labelLarge)
                    Text("上滑取消", style = MaterialTheme.typography.labelLarge)
                }
            }
        } else if (maxWidth >= (180 + 100 * fontScale).dp) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = cancel) { Text("取消") }
                RecordingMeter(seconds, waveform, Modifier.weight(1f))
                PrimaryButton(onClick = send) { Text("发送语音") }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                RecordingMeter(seconds, waveform, Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TextButton(onClick = cancel) { Text("取消") }
                    PrimaryButton(onClick = send) { Text("发送语音") }
                }
            }
        }
    }
}

@Composable
private fun RecordingMeter(seconds: Long, waveform: List<Float>, modifier: Modifier,
                           showLabel: Boolean = true, waveColor: Color = SelectedInk) {
    Column(modifier) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
            Box(Modifier.size(7.dp).background(waveColor, CircleShape))
            if (showLabel) Text("录音中", style = MaterialTheme.typography.labelLarge, color = Ink)
            Text(durationLabel(seconds), style = MaterialTheme.typography.labelLarge)
        }
        Canvas(Modifier.fillMaxWidth().height(18.dp)) {
            val step = size.width / waveform.size
            waveform.forEachIndexed { index, level ->
                val x = (index + 0.5f) * step
                val half = (1.5.dp.toPx() + level * size.height * 0.35f).coerceAtMost(size.height / 2f)
                drawLine(waveColor, Offset(x, center.y - half), Offset(x, center.y + half), 2.dp.toPx(), StrokeCap.Round)
            }
        }
    }
}

internal fun chatPreview(message: JSONObject) = if (message.optBoolean("recalled")) "消息已撤回" else when (message.optString("kind")) {
    "location_exchange" -> "位置互换"
    "period" -> "经期卡片"
    "image" -> "图片"
    "voice" -> "语音"
    "share" -> message.optString("body").ifBlank { "照片分享" }
    else -> message.optString("body")
}

internal fun timeLabel(value: String): String {
    if (value.length < 19) return ""
    val local = LocalDateTime.parse(value.take(19).replace(' ', 'T')).atOffset(ZoneOffset.UTC).atZoneSameInstant(ZoneId.systemDefault())
    val today = java.time.LocalDate.now()
    return local.format(DateTimeFormatter.ofPattern(if (local.toLocalDate() == today) "HH:mm" else "MM-dd HH:mm"))
}

private class VoiceCapture(context: Context, private val file: File) {
    private val recorder = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
    private var closed = false
    private val startedAt: Long

    init {
        try {
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            recorder.setAudioEncodingBitRate(64_000)
            recorder.setMaxDuration(120_000)
            recorder.setOutputFile(file.path)
            recorder.prepare()
            recorder.start()
            startedAt = SystemClock.elapsedRealtime()
        } catch (error: Exception) {
            recorder.release()
            file.delete()
            throw error
        }
    }

    fun level(): Float = try {
        if (closed) 0f else kotlin.math.sqrt(recorder.maxAmplitude.coerceIn(0, 32_767) / 32_767f)
    } catch (_: IllegalStateException) {
        0f
    }

    fun finish(send: Boolean): Attachment? {
        if (closed) return null
        closed = true
        val valid = try { recorder.stop(); true } catch (_: RuntimeException) { false } finally { recorder.release() }
        if (send && valid && SystemClock.elapsedRealtime() - startedAt >= 350 && file.length() > 0) {
            return Attachment(file.name, "audio/mp4", file)
        }
        file.delete()
        return null
    }
}

private enum class Playback { READY, LOADING, PLAYING, FAILED }

@Composable
internal fun DeferredVoice(repo: CoupleRepository, message: JSONObject, menu: (() -> Unit)?) {
    var file by remember(message.id) { mutableStateOf<File?>(null) }
    var busy by remember(message.id) { mutableStateOf(false) }
    var failed by remember(message.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val ready = file
    if (ready != null) VoicePlayer(ready, Modifier, menu, true)
    else Box(Modifier.heightIn(min = 48.dp).width(188.dp).messageGesture(menu, "播放语音") {
        if (!busy) {
            busy = true
            scope.launch {
                try { file = repo.loadMedia("messages", message, "media", 0) }
                catch (_: java.io.IOException) { failed = true }
                finally { busy = false }
            }
        }
    }, contentAlignment = Alignment.CenterStart) {
        Text(if (busy) "加载中…" else if (failed) "加载失败，重试" else "播放语音", color = SelectedInk)
    }
}

@Composable
internal fun VoicePlayer(file: File, modifier: Modifier, openMenu: (() -> Unit)?, autoPlay: Boolean = false) {
    val duration by produceState<Long?>(null, file) {
        value = withContext(Dispatchers.IO) {
            val metadata = MediaMetadataRetriever()
            try {
                metadata.setDataSource(file.path)
                metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.let { (it + 999) / 1_000 }
            } catch (_: RuntimeException) {
                null
            } finally {
                runCatching { metadata.release() }
            }
        }
    }
    var player by remember(file) { mutableStateOf<MediaPlayer?>(null) }
    var state by remember(file) { mutableStateOf(Playback.READY) }
    var progress by remember(file) { mutableFloatStateOf(0f) }
    var seeking by remember(file) { mutableStateOf(false) }
    fun seek(fraction: Float) {
        progress = fraction.coerceIn(0f, 1f)
        player?.takeIf { state == Playback.PLAYING }?.let { playing ->
            runCatching { playing.seekTo((playing.duration * progress).toLong(), MediaPlayer.SEEK_CLOSEST) }
        }
    }
    val current by rememberUpdatedState(player)
    DisposableEffect(file) { onDispose { current?.release() } }
    LaunchedEffect(player, state) {
        val playing = player
        if (playing != null && state == Playback.PLAYING) {
            while (player === playing && state == Playback.PLAYING) {
                if (!seeking) progress = runCatching {
                    (playing.currentPosition.toFloat() / playing.duration.coerceAtLeast(1)).coerceIn(0f, 1f)
                }.getOrDefault(0f)
                delay(100)
            }
        }
    }
    val playLabel = when (state) {
        Playback.READY -> "播放语音"
        Playback.LOADING -> "取消加载语音"
        Playback.PLAYING -> "停止播放"
        Playback.FAILED -> "播放失败，重试"
    }
    fun toggleVoice() {
        val playing = player
        if (playing != null) {
            playing.release()
            player = null
            state = Playback.READY
            progress = 0f
        } else {
            val created = MediaPlayer()
            try {
                created.setDataSource(file.path)
                created.setOnPreparedListener {
                    if (player === it) {
                        try {
                            if (progress > 0f) it.seekTo((it.duration * progress).toLong(), MediaPlayer.SEEK_CLOSEST)
                            it.start()
                            state = Playback.PLAYING
                        } catch (_: IllegalStateException) {
                            it.release()
                            player = null
                            state = Playback.FAILED
                        }
                    }
                }
                created.setOnCompletionListener {
                    if (player === it) {
                        it.release()
                        player = null
                        state = Playback.READY
                        progress = 0f
                    }
                }
                created.setOnErrorListener { failed, _, _ ->
                    if (player === failed) {
                        failed.release()
                        player = null
                        state = Playback.FAILED
                    }
                    true
                }
                player = created
                state = Playback.LOADING
                created.prepareAsync()
            } catch (_: Exception) {
                created.release()
                player = null
                state = Playback.FAILED
            }
        }
    }
    LaunchedEffect(file) { if (autoPlay) toggleVoice() }
    Row(modifier.width(188.dp).heightIn(min = 48.dp).messageGesture(openMenu, playLabel) { toggleVoice() },
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            when (state) {
                Playback.LOADING -> CircularProgressIndicator(Modifier.size(16.dp), color = SelectedInk, strokeWidth = 2.dp)
                Playback.PLAYING -> Box(Modifier.size(10.dp).background(SelectedInk, RoundedCornerShape(1.dp)))
                else -> Icon(Icons.Default.PlayArrow, null, tint = SelectedInk)
            }
        }
        if (state == Playback.FAILED) {
            Text("重试播放", color = Terracotta, style = MaterialTheme.typography.labelLarge)
        } else {
            VoiceProgress(progress, Modifier.weight(1f), seek = ::seek, dragging = { seeking = it })
            Text(duration?.let(::durationLabel) ?: "语音", style = MaterialTheme.typography.labelLarge)
        }
    }
}

private val voiceTrack = floatArrayOf(.18f, .35f, .50f, .30f, .72f, .88f, .46f, .62f, .34f, .73f, .98f,
    .53f, .75f, .33f, .55f, .82f, .40f, .61f, .76f, .42f, .30f, .17f)

@Composable
private fun VoiceProgress(progress: Float, modifier: Modifier, seek: (Float) -> Unit, dragging: (Boolean) -> Unit) {
    val onSeek by rememberUpdatedState(seek)
    val onDrag by rememberUpdatedState(dragging)
    val playedColor = Rose
    val remainingColor = SelectedInk.copy(alpha = .55f)
    Canvas(modifier.height(48.dp).pointerInput(Unit) {
        detectHorizontalDragGestures(
            onDragStart = { onDrag(true); onSeek(it.x / size.width.coerceAtLeast(1)) },
            onDragEnd = { onDrag(false) }, onDragCancel = { onDrag(false) },
        ) { change, _ -> onSeek(change.position.x / size.width.coerceAtLeast(1)) }
    }.semantics {
        contentDescription = "语音播放进度"
        progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f)
        setProgress { seek(it); true }
    }) {
        val step = size.width / voiceTrack.size
        voiceTrack.forEachIndexed { index, amplitude ->
            val x = (index + .5f) * step
            val half = 12.dp.toPx() * amplitude
            drawLine(if (x <= size.width * progress) playedColor else remainingColor,
                Offset(x, center.y - half), Offset(x, center.y + half), 1.6.dp.toPx(), StrokeCap.Round)
        }
    }
}

private fun durationLabel(seconds: Long) = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
