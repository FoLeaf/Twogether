package app.couplespace.twogether

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONObject

private val moods = linkedMapOf(
    "happy" to "开心", "calm" to "平静", "miss" to "想你",
    "tired" to "疲惫", "anxious" to "焦虑", "sad" to "难过",
)

@Composable
internal fun MoodPanel(repo: CoupleRepository, data: ScreenData, day: String, writeReply: (String) -> Unit) {
    val session = data.session ?: return
    val today = data.items("moods").filter { it.optString("day") == day }
    val own = today.firstOrNull { it.optString("owner") == session.id }
    val partner = today.firstOrNull { it.optString("owner") != session.id }
    var editing by rememberSaveable(day) { mutableStateOf(false) }
    var choice by rememberSaveable(day) { mutableStateOf("") }
    var status by rememberSaveable(day) { mutableStateOf("") }
    var saved by remember(day) { mutableStateOf(false) }
    var pending by remember(day) { mutableStateOf(false) }
    var failure by remember(day) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val tooLong = status.codePointCount(0, status.length) > 60

    fun submit(mood: String?, statusText: String = "") {
        pending = true
        failure = null
        scope.launch {
            try {
                failure = attempt("心情未保存，请重试") {
                    repo.updateMood(day, mood, statusText)
                    saved = true
                }
            } finally { if (!saved) pending = false }
        }
    }

    val edit = {
        choice = own?.optString("mood").orEmpty()
        status = own?.optString("status").orEmpty()
        failure = null
        editing = true
    }
    LetterCard {
        if (partner != null) MoodSummary(if (partner.optString("status").isBlank()) "${LocalPortraits.current.partner.name}的心情" else "给你的短笺", partner, false)
        if (own != null && partner != null) HorizontalDivider(color = Line)
        if (own != null) MoodSummary(LocalPortraits.current.me.name, own, true)
        if (own == null && partner == null) Text("今天，想和对方说点什么？", style = LetterStyle)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (partner != null) {
                PrimaryButton(onClick = {
                    writeReply(partner.optString("status").ifBlank { moods[partner.optString("mood")].orEmpty() })
                }, modifier = Modifier.weight(1f)) {
                    Icon(ReplyIcon, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("写回信")
                }
                FilledTonalButton(onClick = edit, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(if (own == null) "说说心情" else "改改心情")
                }
            } else PrimaryButton(onClick = edit, modifier = Modifier.fillMaxWidth()) {
                Text(if (own == null) "说说心情" else "改改心情")
            }
        }
    }

    if (editing) ActionSheet(onDismiss = { editing = false }, dismissEnabled = !pending,
        onSaved = if (saved) ({ editing = false; saved = false; pending = false }) else null) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = PageMargin).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (own == null) "今天感觉怎么样？" else "改改心情", Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            moods.keys.chunked(3).forEach { choices ->
                Segments(choices, choice, { choice = it; failure = null }, enabled = !pending) { moods.getValue(it) }
            }
            val feedback = if (tooLong) "最多 60 字" else failure
            OutlinedTextField(status, { status = it; failure = null }, Modifier.fillMaxWidth(),
                label = { Text("给对方留句话（选填）") }, enabled = !pending, maxLines = 3, shape = ControlShape,
                isError = feedback != null, supportingText = feedback?.let { { Text(it) } }, colors = fieldColors())
            PrimaryButton(enabled = choice in moods && !tooLong, working = pending, onClick = { submit(choice, status) },
                modifier = Modifier.fillMaxWidth()) { Text("保存心情") }
            if (own != null) TextButton(enabled = !pending, modifier = Modifier.align(Alignment.CenterHorizontally),
                onClick = { submit(null) }) { Text("清除心情", color = Terracotta) }
            if (own == null) TextButton(enabled = !pending, modifier = Modifier.align(Alignment.CenterHorizontally),
                onClick = LocalSheetDismiss.current) { Text("取消") }
        }
    }
}

@Composable
private fun MoodSummary(label: String, row: JSONObject, own: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        GardenAvatar(own, Modifier.size(32.dp))
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Surface(shape = ControlShape, color = MaterialTheme.colorScheme.tertiaryContainer) {
            Text(moods[row.optString("mood")].orEmpty(), Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                style = MaterialTheme.typography.labelLarge)
        }
    }
    row.optString("status").takeIf(String::isNotBlank)?.let { Text(it, style = LetterStyle) }
}
