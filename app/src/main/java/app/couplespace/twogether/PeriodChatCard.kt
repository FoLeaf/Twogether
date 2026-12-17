package app.couplespace.twogether

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate

private val periodSubtitleKinds = setOf("record", "start", "end", "intimacy", "performance", "selfReport")

private fun periodCardIcon(kind: String, payload: JSONObject?): ImageVector = when {
    isDailyPeriodRecord(kind, payload) -> CalendarIcon
    else -> when (kind) {
        "care", "request", "quiz" -> ChatIcon
        "proposal", "painProposal" -> CalendarIcon
        "performance", "selfReport", "intimacy" -> CoupleIcon
        else -> PeriodIcon
    }
}

private fun periodFieldIcon(field: String): ImageVector = when (field) {
    "pain" -> PeriodPainIcon
    "mood" -> Icons.Outlined.Face
    "performance" -> Icons.Outlined.FavoriteBorder
    else -> PeriodIcon
}

private fun periodCardSubtitle(payload: JSONObject?): String? {
    if (payload == null) return null
    fun label(value: String) = value.takeIf(String::isNotBlank)?.let { runCatching { LocalDate.parse(it).monthDayLabel() }.getOrNull() }
    label(payload.optString("day"))?.let { return it }
    val from = label(payload.optString("start")) ?: return null
    val to = label(payload.optString("end"))
    return if (to != null) "$from 至 $to" else "$from 起"
}

@Composable
private fun PeriodChatCardBody(content: PeriodCardContent) {
    content.text?.let {
        Text(it, color = Ink, style = MaterialTheme.typography.bodyLarge)
    }
    for ((_, label, value) in content.details) {
        ChatCardRow(label, value)
    }
    if (content.notes.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((key, label, value) in content.notes) {
                ChatCardChip(periodFieldIcon(key), label, value)
            }
        }
    }
    content.quizScore?.let { ChatCardRow("答题结果", it) }
}

private enum class PeriodCardAction { ACCEPT, REJECT, REPLY }

@Composable
internal fun PeriodChatCard(repo: CoupleRepository, message: JSONObject, mine: Boolean, visible: Boolean,
                            openPeriod: (String, String, String?) -> Unit) {
    val scope = rememberCoroutineScope()
    val state = message.optString("periodState")
    var reload by remember(message.id) { mutableIntStateOf(0) }
    var card by remember(message.id, state, visible, reload) { mutableStateOf<JSONObject?>(null) }
    var error by remember(message.id, state, visible, reload) { mutableStateOf<String?>(null) }
    var pendingAction by remember(message.id) { mutableStateOf<PeriodCardAction?>(null) }
    val busy = pendingAction != null
    var replying by rememberSaveable(message.id) { mutableStateOf(false) }
    LaunchedEffect(message.id, state, visible, reload) {
        if (visible && state != "revoked") {
            error = attempt("卡片加载失败，请重试") { card = repo.periodCard(message.id, "GET") }
        }
    }
    fun perform(operation: PeriodCardAction, label: String, action: suspend () -> Unit) {
        if (pendingAction != null) return
        pendingAction = operation
        error = null
        scope.launch {
            try {
                error = attempt(label, action)
            } finally {
                pendingAction = null
            }
        }
    }
    val detail = card
    val kind = detail?.optString("kind").orEmpty()
    val payload = detail?.optJSONObject("payload")
    val cardState = detail?.optString("state").orEmpty()

    if (state == "revoked" || cardState == "revoked") {
        ChatCard(Icons.Outlined.Lock, "经期记录已停止共享", status = "已失效", muted = true)
        return
    }
    if (detail == null) {
        val loadError = error
        val loading = visible && loadError == null
        ChatCard(
            icon = PeriodIcon,
            title = "经期卡片",
            body = when {
                loading -> ({ CircularProgressIndicator(Modifier.size(18.dp), color = Muted, strokeWidth = 2.dp) })
                loadError != null -> ({ Text(loadError, color = Terracotta, style = MaterialTheme.typography.bodySmall) })
                else -> null
            },
            actions = if (loadError == null) null else ({ ChatCardAction("重试", onClick = { reload++ }) }),
        )
        return
    }

    val data = payload ?: json()
    val title = when {
        kind == "invite" && mine -> "邀请伴侣启用经期日历"
        data.optBoolean("performanceReceipt") -> "表现确认"
        data.optBoolean("quizResult") -> "周期答题结果"
        else -> periodCardTitle(kind, payload)
    }
    val subtitle = if (kind in periodSubtitleKinds) periodCardSubtitle(payload) else null
    val status = when (cardState) {
        "waiting" -> if (kind == "request") "待回复" else "待处理"
        "submitted" -> "待核对"
        "accepted" -> if (kind == "performance") "已确认" else "已接受"
        "rejected" -> "已拒绝"
        else -> null
    }
    val showQuizScore = data.optBoolean("quizResult") || (cardState == "accepted" && detail.optString("receipt").isBlank())
    val content = periodCardContent(kind, data, showQuizScore, includeDates = subtitle == null) { value ->
        runCatching { LocalDate.parse(value).monthDayLabel() }.getOrDefault(value)
    }

    val actionable = detail.optBoolean("actionable")
    val canRespond = cardState == "waiting" && !mine &&
        (kind == "care" || kind in listOf("request", "proposal") && !actionable)
    val canCare = cardState == "shared" && !mine && kind in listOf("record", "start", "end", "intimacy")
    val openLabel = when {
        kind == "invite" -> "去启用".takeIf { !mine && actionable }
        canRespond || !(kind in periodReviewKinds || cardState == "shared" && kind != "care") -> null
        kind == "quiz" && actionable -> "开始答题"
        actionable -> "处理"
        else -> "打开经期日历"
    }

    val actions: (@Composable () -> Unit)? = when {
        canRespond -> ({
            ChatCardAction("拒绝", enabled = !busy, working = pendingAction == PeriodCardAction.REJECT, onClick = {
                perform(PeriodCardAction.REJECT, "拒绝失败，请重试") {
                    card = repo.periodCard(message.id, "PUT", json("accept" to false))
                }
            })
            ChatCardAction(if (kind == "proposal") "接受并记录" else "接受", primary = true, enabled = !busy,
                working = pendingAction == PeriodCardAction.ACCEPT, onClick = {
                    perform(PeriodCardAction.ACCEPT, "接受失败，请重试") {
                        card = repo.periodCard(message.id, "PUT", json("accept" to true))
                    }
                })
        })
        canCare || openLabel != null -> ({
            if (canCare) {
                ChatCardAction("回复关心", primary = true, enabled = !busy, onClick = { replying = true; error = null })
            }
            if (openLabel != null) {
                ChatCardAction(openLabel, primary = !canCare, onClick = {
                    val day = data.optString("day").ifBlank { data.optString("start") }
                    openPeriod(message.id, kind, day.takeIf(String::isNotBlank))
                })
            }
        })
        else -> null
    }

    ChatCard(
        icon = periodCardIcon(kind, payload),
        title = title,
        subtitle = subtitle,
        status = status,
        statusAlert = cardState == "waiting" || cardState == "submitted",
        body = if (!content.hasContent && error == null) null else ({
            PeriodChatCardBody(content)
            error?.let { Text(it, color = Terracotta, style = MaterialTheme.typography.bodySmall) }
        }),
        actions = actions,
    )
    if (replying && visible) PeriodTextComposer(false, busy, cardState == "shared", error,
        close = { replying = false; error = null }) { text ->
        perform(PeriodCardAction.REPLY, "关心未能加入发送队列，请重试") {
            val current = repo.periodCard(message.id, "GET")
            card = current
            if (current.optString("state") == "shared") repo.enqueue("text", text, reply = message.id)
            replying = false
        }
    }
}
