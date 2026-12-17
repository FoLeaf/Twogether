package app.couplespace.twogether

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject

private val carePresets = mapOf(
    "热饮" to "想喝点热的吗？我给你准备。", "抱抱" to GardenHugMessage, "送用品" to "缺什么用品告诉我",
)
private val requestPresets = mapOf(
    "热饮" to "我想喝一杯热饮", "抱抱" to "可以抱抱我吗", "买用品" to "可以帮我买经期用品吗",
)

@Composable
internal fun CareButtons(request: Boolean, enabled: Boolean, selectedText: String, choose: (String) -> Unit) {
    val presets = if (request) requestPresets else carePresets
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        for ((label, message) in presets) {
            val active = selectedText == message
            Surface(onClick = { choose(message) }, enabled = enabled,
                modifier = Modifier.weight(1f).semantics { selected = active },
                color = if (active) Blush else Paper, shape = RoundedCornerShape(18.dp), shadowElevation = 1.dp) {
                Column(Modifier.padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    CareGlyph(label, 44.dp)
                    Text(label, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

internal data class PeriodLetter(val id: String, val title: String, val text: String, val time: String,
                                 val waiting: Boolean = false, val incoming: Boolean = true, val record: JSONObject? = null)

internal data class PeriodMail(val letter: PeriodLetter? = null, val record: PeriodLetter? = null)

// Card payloads are never persisted. Only explicitly linked chat replies belong in the assistant.
@Composable
internal fun periodMail(repo: CoupleRepository, session: Session, complete: Boolean, visible: Boolean,
                        request: String?): PeriodMail {
    if (!visible) return PeriodMail()
    val data by repo.state.collectAsState()
    val history = data.items("messages")
    val candidates = remember(history) {
        // Bound the preview work on long chat histories. The inbox is always loaded first.
        history.asReversed().asSequence().filter {
            it.optString("kind") == "period" && !it.optBoolean("recalled") && it.optString("periodState") != "revoked"
        }.take(12).associate { it.id to it.optString("periodState") }
    }
    val owned = remember(history, candidates, session.id) {
        history.filter { it.id in candidates && it.optString("owner") == session.id }.mapTo(mutableSetOf()) { it.id }
    }
    val cards = remember(session.id, complete) { mutableStateMapOf<String, JSONObject>() }
    LaunchedEffect(candidates, request) {
        val ids = (listOfNotNull(request) + candidates.keys).distinct()
        cards.keys.toList().filterNot { it in ids }.forEach { cards.remove(it) }
        for (id in ids) {
            if (cards[id]?.optString("state") == candidates[id] && id in cards) continue
            attempt("卡片加载失败") { cards[id] = repo.periodCard(id, "GET") }
        }
    }
    fun time(id: String) = history.lastOrNull { it.id == id }?.let { timeLabel(it.optString("created")) }.orEmpty()
    val valid = candidates.keys.filter { id ->
        val detail = cards[id]
        detail != null && detail.optString("state") == candidates[id] &&
            when (detail.optString("kind")) {
                "care" -> (id in owned) != complete
                "record", "request", "start", "end" -> (id in owned) == complete
                else -> false
            }
    }
    val daily = valid.firstOrNull { id ->
        val detail = cards.getValue(id)
        detail.optString("state") == "shared" && isDailyPeriodRecord(detail.optString("kind"), detail.optJSONObject("payload"))
    }?.let { id -> PeriodLetter(id, "伴侣分享的记录", "", time(id), record = cards[id]?.optJSONObject("payload")) }
    val wish = (request ?: valid.firstOrNull { cards[it]?.optString("kind") == "request" })?.let { id ->
        val card = cards[id] ?: return@let null
        val state = card.optString("state")
        if (state == "revoked" || (id != request && state != candidates[id])) return@let null
        val status = when (state) {
            "accepted" -> "已答应"
            "rejected" -> "已拒绝"
            else -> "待回复"
        }
        PeriodLetter(id, if (complete) "我的心愿 · $status" else if (state == "waiting") "伴侣的心愿" else "伴侣的心愿 · $status",
            card.optJSONObject("payload")?.optString("text").orEmpty(), time(id), state == "waiting" && card.optBoolean("actionable"), incoming = !complete)
    }
    val reply = remember(history, valid, session.id) {
        val linked = valid.toMutableSet()
        var received: JSONObject? = null
        for (msg in history) {
            if (msg.optBoolean("recalled") || msg.optString("kind") != "text" || msg.optString("reply") !in linked) continue
            linked.add(msg.id)
            if (msg.optString("owner") != session.id) received = msg
        }
        received?.let { PeriodLetter(it.id, "来自伴侣的信", it.optString("body"), timeLabel(it.optString("created"))) }
    }
    val care = valid.firstOrNull { complete && cards[it]?.optString("kind") == "care" }?.let { id ->
        cards[id]?.optJSONObject("payload")?.optString("text")?.takeIf { it.isNotBlank() }?.let {
            PeriodLetter(id, "来自伴侣的信", it, time(id))
        }
    }
    val latest = remember(history, wish, reply, care) {
        if (wish?.waiting == true) wish
        else listOfNotNull(wish, reply, care).maxByOrNull { item -> history.indexOfLast { it.id == item.id } }
    }
    return PeriodMail(latest, daily.takeUnless { complete })
}

@Composable
internal fun PeriodLetterCard(letter: PeriodLetter?, busy: Boolean, open: (String) -> Unit,
                              reply: ((String) -> Unit)?, request: (() -> Unit)? = null, accept: (() -> Unit)? = null) {
    if (letter == null && request == null) return
    LetterCard {
        if (letter != null) {
            Row(Modifier.fillMaxWidth().clickable(enabled = !busy, role = Role.Button) { open(letter.id) },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GardenAvatar(!letter.incoming, Modifier.size(34.dp))
                Text(letter.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text(letter.time, style = MaterialTheme.typography.bodySmall, color = Muted)
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(18.dp))
            }
            if (letter.text.isNotBlank()) Text(letter.text, Modifier.fillMaxWidth().clickable(enabled = !busy) { open(letter.id) },
                style = LetterStyle, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (accept != null || reply != null || request != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            if (accept != null) GardenButton("交给我吧", Icons.Filled.Check, Modifier.weight(1.2f), !busy, true, accept)
            if (reply != null && letter != null) GardenButton("回信", ReplyIcon, Modifier.weight(1f), !busy, accept == null) { reply(letter.id) }
            if (request != null) GardenButton("请对方帮忙", Icons.Outlined.FavoriteBorder, Modifier.weight(1.25f), !busy, reply == null, request)
        }
    }
}

@Composable
internal fun SharedDayCard(card: PeriodLetter, open: (String) -> Unit) {
    val note = card.record ?: return
    Surface(onClick = { open(card.id) }, shape = Panel, color = Paper, shadowElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(card.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text(note.periodDate("day")?.monthDayLabel().orEmpty(), color = Muted, style = MaterialTheme.typography.bodySmall)
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(18.dp))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((key, label) in noteFields) {
                    val value = note.optString(key).takeIf { it.isNotBlank() } ?: continue
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (key in listOf("flow", "pain", "mood")) PeriodGlyph(key, value, 30.dp)
                        Column {
                            Text(label, color = Muted, style = MaterialTheme.typography.bodySmall)
                            Text(value, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
    }
}
