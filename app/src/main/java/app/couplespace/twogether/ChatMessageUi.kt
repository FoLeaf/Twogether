package app.couplespace.twogether

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.Placeable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import org.json.JSONObject
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.roundToInt

internal val chatReactions = linkedMapOf(
    "❤️" to "爱心", "🥰" to "喜欢", "😂" to "大笑", "👍" to "赞", "😮" to "惊讶", "😢" to "难过",
)

internal fun JSONObject.canReact() = !optBoolean("pending") && !optBoolean("recalled") &&
    optString("kind") in setOf("text", "image", "voice", "share")

internal fun JSONObject.reactions(): Map<String, String> {
    val reactions = optJSONObject("reactions") ?: return emptyMap()
    return reactions.keys().asSequence().associateWith { reactions.optString(it) }
        .filterValues { it in chatReactions }
}

internal fun JSONObject.canRecall(member: String) = optString("owner") == member && !optBoolean("pending") &&
    !optBoolean("recalled") && optString("kind") !in setOf("location_exchange", "period")

internal fun JSONObject.canKeep(member: String) = isShare && !optBoolean("pending") && !optBoolean("recalled") &&
    optString("keptBy").let { it.isBlank() || it == member }

internal sealed interface ChatLine {
    val key: String

    data class Day(val date: LocalDate) : ChatLine {
        override val key = "day-$date"
    }

    data class Message(val record: JSONObject, val time: String, val joinsOlder: Boolean, val joinsNewer: Boolean) : ChatLine {
        override val key = record.id
    }
}

internal fun chatLines(messages: List<JSONObject>): List<ChatLine> {
    val dates = messages.map { chatDate(it.optString("created")) }
    fun grouped(first: Int, second: Int): Boolean {
        val a = messages.getOrNull(first) ?: return false
        val b = messages.getOrNull(second) ?: return false
        if (a.optBoolean("recalled") || b.optBoolean("recalled") || a.optString("owner") != b.optString("owner")) return false
        val from = dates[first]
        val to = dates[second]
        return if (from == null || to == null) from == null && to == null
        else from.toLocalDate() == to.toLocalDate() && Duration.between(from, to).abs() <= Duration.ofMinutes(2)
    }
    return buildList {
        messages.forEachIndexed { index, message ->
            val date = dates[index]
            add(ChatLine.Message(message, date?.format(chatClock).orEmpty(), grouped(index, index + 1), grouped(index, index - 1)))
            if (date != null && date.toLocalDate() != dates.getOrNull(index + 1)?.toLocalDate()) add(ChatLine.Day(date.toLocalDate()))
        }
    }
}

private val chatClock = DateTimeFormatter.ofPattern("HH:mm")
private val chatDay = DateTimeFormatter.ofPattern("M月d日")
private val chatYear = DateTimeFormatter.ofPattern("yyyy年M月d日")

private fun chatDate(value: String): ZonedDateTime? = if (value.length < 19) null else runCatching {
    LocalDateTime.parse(value.take(19).replace(' ', 'T')).atOffset(ZoneOffset.UTC).atZoneSameInstant(ZoneId.systemDefault())
}.getOrNull()

@Composable
internal fun ChatDayLabel(date: LocalDate) {
    val today = LocalDate.now()
    val label = when {
        date == today -> "今天"
        date == today.minusDays(1) -> "昨天"
        date.year == today.year -> date.format(chatDay)
        else -> date.format(chatYear)
    }
    Box(Modifier.fillMaxWidth().padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
        Text(label, Modifier.background(Blush, CircleShape).padding(horizontal = 12.dp, vertical = 4.dp),
            color = SelectedInk, style = MaterialTheme.typography.labelMedium)
    }
}

internal data class ChatMenuAnchor(val id: String, val bounds: Rect)

@Composable
internal fun ChatMessage(
    line: ChatLine.Message,
    repo: CoupleRepository,
    location: LiveLocation,
    data: ScreenData,
    byId: Map<String, JSONObject>,
    member: String,
    visible: Boolean,
    read: Boolean,
    highlighted: Boolean,
    reactions: Map<String, String>,
    openMenu: (ChatMenuAnchor) -> Unit,
    reply: () -> Unit,
    photo: () -> Unit,
    jumpTo: (String) -> Unit,
    openPeriod: (String, String, String?) -> Unit,
    react: (String) -> Unit,
    retry: (Boolean) -> Unit,
) {
    val message = line.record
    val mine = message.optString("owner") == member
    val pending = message.optBoolean("pending")
    val failed = message.optBoolean("failed")
    if (message.optBoolean("recalled")) {
        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text("消息已撤回", color = Muted, style = MaterialTheme.typography.labelMedium)
        }
        return
    }
    val kind = message.optString("kind")
    val card = kind == "period" || kind == "location_exchange"
    val media = when (kind) {
        "image", "share" -> mediaAt(repo, data, "messages", message, "media", size=AlbumSize.TILE)
        "voice" -> remember(message.id,pending) { repo.mediaFile("messages",message,"media") }
        else -> null
    }
    val photoMedia = media != null && (kind == "image" || message.isShare)
    val kept = message.isShare && message.optString("keptBy").isNotBlank()
    val surface = if (mine) Blush else Paper
    val shape = RoundedCornerShape(
        topStart = if (!mine && line.joinsOlder) 8.dp else 18.dp,
        topEnd = if (mine && line.joinsOlder) 8.dp else 18.dp,
        bottomEnd = if (mine && line.joinsNewer) 8.dp else 18.dp,
        bottomStart = if (!mine && line.joinsNewer) 8.dp else 18.dp,
    )
    var bounds by remember(message.id) { mutableStateOf(Rect.Zero) }
    val showMenu: (() -> Unit)? = if (pending) null else ({
        if (bounds.width > 0f) openMenu(ChatMenuAnchor(message.id, bounds))
    })
    var drag by remember(message.id) { mutableFloatStateOf(0f) }
    val translation by animateFloatAsState(drag, if (drag > 0f) snap() else tween(150), label = "Reply swipe")
    val swipeOffset = if (translation == 0f) Modifier else Modifier.graphicsLayer { translationX = -translation }
    val affordance = with(LocalDensity.current) { 56.dp.toPx() }
    Row(Modifier.fillMaxWidth().padding(top = if (line.joinsOlder) 3.dp else 8.dp)
        .then(if (highlighted) Modifier.background(Blush.copy(alpha = 0.55f), ControlShape) else Modifier),
        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Bottom) {
        if (!mine) MessageAvatar(false, line.joinsOlder)
        Column(Modifier.weight(1f, fill = false).widthIn(max = MessageWidth),
            horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
            if (card) {
                Column(Modifier.clipMessageContent(shape).background(surface).padding(vertical = 3.dp)) {
                    when (kind) {
                        "period" -> PeriodChatCard(repo, message, mine, visible, openPeriod)
                        else -> LocationExchangeCard(repo, location, message, mine, visible)
                    }
                    ChatMessageStatus(line.time, mine, pending, failed, read,
                        Modifier.align(Alignment.End).padding(end = 13.dp, bottom = 6.dp))
                }
            } else Box {
                if (translation > 0f) {
                    Icon(ReplyIcon, null, Modifier.align(Alignment.CenterEnd).size(36.dp)
                        .graphicsLayer { alpha = (translation / affordance).coerceIn(0f, 1f) }
                        .background(Blush, CircleShape).padding(8.dp), tint = Rose)
                }
                Column(swipeOffset
                    .onGloballyPositioned { coordinates ->
                        val topLeft = coordinates.localToScreen(Offset.Zero)
                        if (topLeft.isSpecified) {
                            bounds = Rect(topLeft, coordinates.localToScreen(
                                Offset(coordinates.size.width.toFloat(), coordinates.size.height.toFloat())))
                        }
                    }
                     .clipMessageContent(shape).background(surface)
                    .swipeToReply(!pending, { drag = it }, reply)
                    .then(when {
                        photoMedia || kind == "image" || (message.isShare && message.filenames("media").isNotEmpty()) ->
                            Modifier.messageGesture(showMenu, "查看图片", photo)
                        else -> Modifier.messageGesture(showMenu)
                    })
                    .padding(horizontal = if (photoMedia) 4.dp else 13.dp, vertical = if (photoMedia) 4.dp else 10.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp), horizontalAlignment = Alignment.End) {
                    message.optString("reply").takeIf(String::isNotBlank)?.let { id ->
                        val original = byId[id]
                        val quoteText = when {
                            original == null -> "引用的消息"
                            original.optBoolean("recalled") -> "消息已撤回"
                            else -> "${if (original.optString("owner") == member) "我" else "对方"} · ${chatPreview(original)}"
                        }
                        QuotePreview(quoteText, Modifier.align(Alignment.Start), if (original == null) null else ({ jumpTo(id) }))
                    }
                    when (kind) {
                        "voice" -> if (media != null) VoicePlayer(media, Modifier.align(Alignment.Start), showMenu)
                            else DeferredVoice(repo, message, showMenu)
                        "text" -> TextWithStatus(message.optString("body"), line.time, mine, pending, failed, read,
                            Modifier.align(Alignment.Start))
                        "image", "share" -> {
                            if (media != null) {
                                Box {
                                    Photo(media, "聊天图片", Modifier.width(244.dp).aspectRatio(1.36f))
                                    if (kind == "image" || message.optString("body").isBlank()) {
                                        ChatMessageStatus(line.time, mine, pending, failed, read,
                                            Modifier.align(Alignment.BottomEnd).padding(4.dp), overPhoto = true, kept = kept)
                                    }
                                }
                            } else if (kind == "image" || message.filenames("media").isNotEmpty()) {
                                Text("图片待同步", Modifier.align(Alignment.Start), color = Muted)
                            }
                            message.optString("body").takeIf(String::isNotBlank)?.let {
                                TextWithStatus(it, line.time, mine, pending, failed, read,
                                    Modifier.align(Alignment.Start).padding(horizontal = if (photoMedia) 6.dp else 0.dp),
                                    kept = kept)
                            }
                        }
                        else -> Text(message.optString("body"), Modifier.align(Alignment.Start), color = Ink)
                    }
                    if (kind != "text" && !photoMedia && (!message.isShare || message.optString("body").isBlank())) {
                        ChatMessageStatus(line.time, mine, pending, failed, read, kept = kept)
                    }
                }
            }
            if (reactions.isNotEmpty()) {
                Box(Modifier.align(Alignment.Start)) { ReactionChips(reactions, member, react) }
            }
            if (failed) FailedMessageActions(retry)
        }
        if (mine) MessageAvatar(true, line.joinsOlder)
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.MessageAvatar(mine: Boolean, grouped: Boolean) {
    Box(Modifier.width(40.dp).align(Alignment.Top), contentAlignment = if (mine) Alignment.TopEnd else Alignment.TopStart) {
        if (!grouped) GardenAvatar(mine, Modifier.size(33.dp))
    }
}

@Composable
private fun TextWithStatus(text: String, time: String, mine: Boolean, pending: Boolean, failed: Boolean, read: Boolean,
                           modifier: Modifier, kept: Boolean = false) {
    val style = MaterialTheme.typography.bodyLarge
    val measurer = rememberTextMeasurer()
    Layout(modifier = modifier, content = {
        Text(text, color = Ink, style = style)
        Box { ChatMessageStatus(time, mine, pending, failed, read, kept = kept) }
    }) { children, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val metadata = children[1].measure(loose)
        val gap = if (metadata.width == 0) 0 else 8.dp.roundToPx()
        val compactWidth = (constraints.maxWidth - metadata.width - gap).coerceAtLeast(0)
        val inline = compactWidth > 0 && measurer.measure(text, style, maxLines = 1,
            constraints = loose.copy(maxWidth = compactWidth)).let { !it.hasVisualOverflow }
        val body = children[0].measure(if (inline) loose.copy(maxWidth = compactWidth) else loose)
        val width = if (inline) body.width + gap + metadata.width else maxOf(body.width, metadata.width)
        val height = if (inline) maxOf(body.height, metadata.height) else body.height + metadata.height
        layout(width, height) {
            body.placeRelative(0, if (inline) (height - body.height) / 2 else 0)
            metadata.placeRelative(width - metadata.width,
                if (inline) (height - metadata.height) / 2 else body.height)
        }
    }
}

@Composable
private fun ChatMessageStatus(time: String, mine: Boolean, pending: Boolean, failed: Boolean, read: Boolean,
                              modifier: Modifier = Modifier, overPhoto: Boolean = false, kept: Boolean = false) {
    if (failed || time.isBlank() && !pending) return
    val tint = if (overPhoto) Color.White else if (mine) SelectedInk else Muted
    Row(modifier.then(if (overPhoto) Modifier.background(Color.Black.copy(alpha = .66f), CircleShape)
        .padding(horizontal = 6.dp, vertical = 2.dp) else Modifier),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (kept) Icon(Icons.Default.Star, "已收藏", Modifier.size(13.dp), tint = tint)
        if (time.isNotBlank()) Text(time, color = tint, style = MaterialTheme.typography.labelSmall)
        if (mine) {
            val icon = if (pending) ClockIcon else if (read) ReadIcon else Icons.Default.Check
            val label = if (pending) "待发送" else if (read) "对方已读" else "已发送"
            Icon(icon, label, Modifier.size(15.dp), tint = tint)
        }
    }
}

@Composable
private fun FailedMessageActions(retry: (Boolean) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) { Text("发送失败", color = Terracotta) }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("重试") }, onClick = { expanded = false; retry(false) })
            DropdownMenuItem(text = { Text("丢弃", color = Terracotta) }, onClick = { expanded = false; retry(true) })
        }
    }
}

@Composable
private fun QuotePreview(text: String, modifier: Modifier, open: (() -> Unit)?) {
    Row(modifier.clipMessageContent(ControlShape).background(Linen).height(IntrinsicSize.Min)
        .then(if (open == null) Modifier else Modifier.clickable(onClickLabel = "查看原消息", onClick = open))
        .padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.fillMaxHeight().width(2.dp).background(Rose, CircleShape))
        Text(text, maxLines = 2, overflow = TextOverflow.Ellipsis, color = Muted, style = MaterialTheme.typography.bodySmall)
    }
}

// Draw the clip with the bubble so Android 11 repaints it when the chat list moves it.
private fun Modifier.clipMessageContent(shape: Shape): Modifier = drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val path = Path().apply { addOutline(outline) }
    onDrawWithContent { clipPath(path) { this@onDrawWithContent.drawContent() } }
}

@Composable
internal fun Modifier.messageGesture(openMenu: (() -> Unit)?, clickLabel: String? = null, click: (() -> Unit)? = null): Modifier {
    if (click != null) {
        return combinedClickable(onClick = click, onClickLabel = clickLabel,
            onLongClick = openMenu, onLongClickLabel = "消息操作")
    }
    if (openMenu == null) return this
    val haptics = LocalHapticFeedback.current
    val latestMenu by rememberUpdatedState(openMenu)
    return semantics { onLongClick("消息操作") { latestMenu(); true } }.pointerInput(haptics) {
        detectTapGestures(onLongPress = {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            latestMenu()
        })
    }
}

@Composable
private fun Modifier.swipeToReply(enabled: Boolean, move: (Float) -> Unit, reply: () -> Unit): Modifier {
    if (!enabled) return this
    val haptics = LocalHapticFeedback.current
    val onMove by rememberUpdatedState(move)
    val onReply by rememberUpdatedState(reply)
    return pointerInput(haptics) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val threshold = 56.dp.toPx()
            var dragging = false
            var feedback = false
            var dx = 0f
            var dy = 0f
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.singleOrNull() ?: break
                    if (change.id != down.id || change.isConsumed) break
                    dx += change.position.x - change.previousPosition.x
                    dy += change.position.y - change.previousPosition.y
                    if (!change.pressed) {
                        if (dragging) {
                            change.consume()
                            if (-dx >= threshold) onReply()
                        }
                        break
                    }
                    if (!dragging) {
                        if (abs(dy) > viewConfiguration.touchSlop || dx > viewConfiguration.touchSlop) break
                        if (-dx <= viewConfiguration.touchSlop || -dx < abs(dy) * 1.2f) continue
                        dragging = true
                    }
                    change.consume()
                    onMove((-dx).coerceIn(0f, threshold * 1.2f))
                    if (!feedback && -dx >= threshold) {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        feedback = true
                    }
                }
            } finally {
                if (dragging) onMove(0f)
            }
        }
    }
}

@Composable
private fun ReactionChips(reactions: Map<String, String>, member: String, react: (String) -> Unit) {
    val counts = reactions.values.groupingBy { it }.eachCount()
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        chatReactions.filterKeys { it in counts }.forEach { (emoji, label) ->
            val count = counts.getValue(emoji)
            val selected = reactions[member] == emoji
            Box(Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(CircleShape)
                .selectable(selected, role = Role.Button, onClick = { react(emoji) })
                .semantics { contentDescription = "$label，$count 人" }, contentAlignment = Alignment.Center) {
                Text(if (count == 1) emoji else "$emoji $count", Modifier
                    .background(if (selected) Blush else Paper, CircleShape).padding(horizontal = 8.dp, vertical = 3.dp),
                    color = Ink, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

internal data class ChatMenuAction(val label: String, val icon: ImageVector, val destructive: Boolean = false, val run: () -> Unit)

private object ChatPopupPosition : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
                                   popupContentSize: IntSize) = IntOffset.Zero
}

@Composable
internal fun ChatMessageMenu(anchor: ChatMenuAnchor, currentReaction: String?, react: ((String) -> Unit)?,
                             actions: List<ChatMenuAction>, dismiss: () -> Unit) {
    val host = LocalView.current
    val titleInsets = systemInsets
    val titleClearance = LocalSheetTitleClearance.current
    val hostLocation = remember { IntArray(2) }
    val progress = remember(anchor) { Animatable(0f) }
    var pendingAction by remember(anchor) { mutableStateOf<(() -> Unit)?>(null) }
    val latestDismiss by rememberUpdatedState(dismiss)
    fun exit(action: () -> Unit = {}) {
        if (pendingAction == null) pendingAction = action
    }
    Popup(popupPositionProvider = ChatPopupPosition, onDismissRequest = { exit() },
        properties = PopupProperties(focusable = true)) {
        val density = LocalDensity.current
        val bottomInset = WindowInsets.safeDrawing.getBottom(density)
        var origin by remember { mutableStateOf(Offset.Unspecified) }
        Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.localToScreen(Offset.Zero) }) {
            if (!origin.isSpecified) return@Box
            val selected = anchor.bounds.translate(-origin)
            LaunchedEffect(anchor, pendingAction) {
                val action = pendingAction
                if (action == null) progress.animateTo(1f, tween(195))
                else {
                    progress.animateTo(0f, tween(125))
                    latestDismiss()
                    action()
                }
            }
            val scrim = if (LocalNight.current) Color.Black else PhotoCanvas
            Canvas(Modifier.matchParentSize().pointerInput(anchor) { detectTapGestures { exit() } }
                .semantics { onLongClick("关闭消息操作") { exit(); true } }) {
                val cutout = Path().apply { addRoundRect(RoundRect(selected, CornerRadius(15.dp.toPx()))) }
                clipPath(cutout, ClipOp.Difference) { drawRect(scrim.copy(alpha = .36f * progress.value)) }
            }
            Layout(content = {
                if (react != null) {
                    Surface(shape = CircleShape, color = Paper, shadowElevation = 8.dp) {
                        Row(Modifier.width(304.dp).padding(horizontal = 4.dp)) {
                            chatReactions.forEach { (emoji, label) ->
                                Box(Modifier.weight(1f).height(48.dp).clip(CircleShape)
                                    .background(if (currentReaction == emoji) Blush else Color.Transparent)
                                    .selectable(currentReaction == emoji, role = Role.Button, onClick = { exit { react(emoji) } })
                                    .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
                                    Text(emoji, fontSize = 23.sp)
                                }
                            }
                        }
                    }
                }
                Surface(shape = RoundedCornerShape(16.dp), color = Paper, shadowElevation = 8.dp) {
                    Column(Modifier.width(194.dp).verticalScroll(rememberScrollState())) {
                        actions.forEachIndexed { index, action ->
                            if (index > 0) HorizontalDivider(color = Line.copy(alpha = .55f))
                            val color = if (action.destructive) Terracotta else Ink
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .clickable(role = Role.Button) { exit(action.run) }.padding(horizontal = 14.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(action.icon, null, Modifier.size(21.dp), tint = color)
                                Text(action.label, color = color)
                            }
                        }
                    }
                }
            }, modifier = Modifier.matchParentSize()) { measurables, constraints ->
                val width = constraints.maxWidth
                val height = constraints.maxHeight
                val gutter = 12.dp.roundToPx()
                val gap = 8.dp.roundToPx()
                // The popup and activity can have different screen origins.
                host.getLocationOnScreen(hostLocation)
                val titleBottom = hostLocation[1] + titleInsets.getTop(this) + titleClearance.roundToPx()
                val minY = (titleBottom - origin.y).roundToInt().coerceAtLeast(0) + gutter
                val maxY = (height - bottomInset - gutter).coerceAtLeast(minY)
                val maxWidth = (width - gutter * 2).coerceAtLeast(0)
                val strip = if (react == null) null else measurables.first().measure(Constraints(maxWidth = maxWidth))
                val stripSpace = if (strip == null) 0 else strip.height + gap
                val menu = measurables.last().measure(Constraints(maxWidth = maxWidth,
                    maxHeight = (maxY - minY - stripSpace).coerceAtLeast(0)))
                val top = selected.top.roundToInt() - gap
                val bottom = (selected.bottom.roundToInt() + gap).coerceAtLeast(minY)
                val stripAbove = strip != null && top - strip.height >= minY
                val menuBelow = bottom + menu.height <= maxY
                val stackHeight = menu.height + stripSpace
                val stackTop = (if (bottom + stackHeight <= maxY) bottom else top - stackHeight)
                    .coerceIn(minY, (maxY - stackHeight).coerceAtLeast(minY))
                fun x(panelWidth: Int): Int = (if (selected.center.x > width / 2f)
                    selected.right.roundToInt() - panelWidth else selected.left.roundToInt())
                    .coerceIn(gutter, (width - gutter - panelWidth).coerceAtLeast(gutter))
                layout(width, height) {
                    // Only transform the painted layers. Keep hit testing, clipping and measured bounds stable.
                    fun Placeable.reveal(y: Int, reactionBar: Boolean = false) {
                        val left = x(this.width)
                        val pivot = ((selected.center.x - left) / this.width.coerceAtLeast(1)).coerceIn(.08f, .92f)
                        val above = y + this.height / 2 < selected.center.y
                        val travel = (if (above) 9.dp else (-9).dp).toPx()
                        placeWithLayer(left, y) {
                            val p = progress.value
                            transformOrigin = TransformOrigin(pivot, if (above) 1f else 0f)
                            alpha = p
                            translationY = travel * (1f - p)
                            scaleX = 1f - (if (reactionBar) .14f else .075f) * (1f - p)
                            scaleY = scaleX
                        }
                    }
                    if (stripAbove && menuBelow) {
                        strip.reveal(top - strip.height, true)
                        menu.reveal(bottom)
                    } else if (strip == null && menuBelow) {
                        menu.reveal(bottom)
                    } else {
                        strip?.reveal(stackTop, true)
                        menu.reveal(stackTop + stripSpace)
                    }
                }
            }
        }
    }
}
