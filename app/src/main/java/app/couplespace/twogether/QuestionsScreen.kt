package app.couplespace.twogether

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import java.time.LocalDate
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

private const val MaxQuestionLength = 200

@Composable
internal fun QuestionsScreen(repo: CoupleRepository, visible: Boolean, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf<JSONObject?>(null) }
    var draftId by rememberSaveable { mutableStateOf(newId()) }
    var busy by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var replacing by rememberSaveable { mutableStateOf<String?>(null) }
    var customQuestion by rememberSaveable { mutableStateOf("") }
    var submittingCustom by remember { mutableStateOf(false) }
    var historyOpen by rememberSaveable { mutableStateOf(false) }
    var openedQuestion by rememberSaveable { mutableStateOf<String?>(null) }
    var withdraw by rememberSaveable { mutableStateOf<String?>(null) }
    var attemptNumber by remember { mutableIntStateOf(0) }
    val active = result?.optJSONObject("active")
    val history = result?.optJSONArray("history")?.objects().orEmpty()
    val own = result?.optJSONArray("private")?.objects().orEmpty()
    val catalogue = result?.optJSONArray("questions")?.objects().orEmpty()
    val question = active?.optString("question").orEmpty()
    var answerKey by rememberSaveable { mutableStateOf("") }
    var answer by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(active?.id, question) {
        if (active != null) {
            val key = "${active.id}:$question"
            if (key != answerKey) {
                answerKey = key
                answer = ""
            }
        }
    }

    LaunchedEffect(visible, busy, attemptNumber) {
        if (!visible) result = null
        else if (!busy) {
            do {
                val failure = attempt("问答未能更新，请重试") { result = repo.questions() }
                loadError = failure
                if (failure != null) result = null
                loading = false
                delay(8_000)
            } while (true)
        }
    }
    fun change(method: String, id: String, payload: JSONObject? = null, then: () -> Unit = {}) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                error = attempt("问答未能更新，请重试") { result = repo.questions(method, id, payload) }
                if (error == null) then()
            } finally {
                busy = false
            }
        }
    }
    fun openPicker(round: String? = null) {
        replacing = round
        error = null
        submittingCustom = false
        picking = true
    }
    fun selectQuestion(payload: JSONObject, custom: Boolean = false) {
        submittingCustom = custom
        val round = replacing
        change(if (round == null) "POST" else "PATCH", round ?: draftId, payload) {
            draftId = newId()
            customQuestion = ""
            picking = false
        }
    }
    val latest = history.firstOrNull()
    if (!historyOpen && !picking) ActionSheet(onDismiss = back, dismissEnabled = !busy) {
        Column(Modifier.fillMaxWidth().imePadding()) {
            Header("想更懂你", back = LocalSheetDismiss.current.takeUnless { busy }) {
                TextButton(onClick = { historyOpen = true }) { Text("历史") }
            }
            LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(PageMargin), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                item {
                    GardenBanner(letter = true)
                    Spacer(Modifier.height(16.dp))
                    if (result == null) {
                        if (loading) CircularProgressIndicator()
                        else {
                            Text(loadError ?: "问答暂不可用", color = Terracotta)
                            TextButton(onClick = { loading = true; attemptNumber++ }) { Text("重试") }
                        }
                    } else if (active == null) {
                        if (latest != null) {
                            QuestionAnswers(latest)
                            TextButton(enabled = !busy, onClick = { withdraw = latest.id; error = null }) {
                                Text("撤回我的答案", color = Terracotta)
                            }
                        }
                        PrimaryButton(enabled = !busy, onClick = { openPicker() }, modifier = Modifier.fillMaxWidth()) {
                            Text("选一个问题")
                        }
                    } else {
                        val submitted = active.optString("answer").isNotEmpty()
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            ToolCard {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(question, Modifier.weight(1f), style = LetterStyle)
                                    if (active.optBoolean("canChange")) TextButton(enabled = !busy, onClick = { openPicker(active.id) }) {
                                        Text("换一题")
                                    }
                                }
                            }
                            if (submitted) {
                                AnswerPanel("我的回答", active.getString("answer"))
                                ToolCard(color = Blush) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Outlined.Lock, null, tint = SelectedInk)
                                        Text("等对方写下答案")
                                    }
                                }
                            } else {
                                if (active.optBoolean("partnerAnswered")) Text("对方已作答", color = Muted)
                                OutlinedTextField(answer, { if (it.length <= 4000) answer = it },
                                    Modifier.fillMaxWidth(), label = { Text("我的回答") }, enabled = !busy,
                                    minLines = 3, maxLines = 8, shape = ControlShape, colors = fieldColors())
                                PrimaryButton(enabled = answer.isNotBlank(), working = busy, modifier = Modifier.fillMaxWidth(), onClick = {
                                    change("PUT", active.id, json("answer" to answer.trim(), "question" to question)) { answer = "" }
                                }) { Text("留下回答") }
                            }
                            TextButton(enabled = !busy, onClick = { withdraw = active.id; error = null }) {
                                Text(if (active.optBoolean("mine")) "撤回本轮" else "跳过")
                            }
                        }
                    }
                    if (error != null && withdraw == null && !picking) Text(error.orEmpty(), color = Terracotta)
                }
            }
        }
    }
    if (historyOpen) {
        val selected = (history + own).firstOrNull { it.id == openedQuestion }
        val closeHistory = {
            if (openedQuestion != null) openedQuestion = null else historyOpen = false
        }
        PanelSheet(if (openedQuestion == null) "问答历史" else "问答详情", closeHistory, dismissEnabled = !busy) {
                LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(PageMargin),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (openedQuestion != null) {
                        if (selected == null) item { Text(loadError ?: "这轮问答已不可见", color = Muted) }
                        else item {
                            QuestionAnswers(selected)
                            TextButton(enabled = !busy, onClick = { withdraw = selected.id; error = null }) {
                                Text("撤回我的答案", color = Terracotta)
                            }
                        }
                    } else {
                        if (result == null) item { Text(loadError ?: "正在更新问答历史", color = Muted) }
                        else if (history.isEmpty() && own.isEmpty()) item { Text("暂无问答历史", color = Muted) }
                        if (history.isNotEmpty()) item { Text("共同问答", style = MaterialTheme.typography.titleMedium) }
                        items(history, key = { it.id }) { row -> HistoryQuestion(row) { openedQuestion = row.id } }
                        if (own.isNotEmpty()) item { Text("仅自己可见", style = MaterialTheme.typography.titleMedium) }
                        items(own, key = { it.id }) { row -> HistoryQuestion(row) { openedQuestion = row.id } }
                    }
                }
        }
    }
    if (picking) PanelSheet("选题", close = { picking = false; error = null }, dismissEnabled = !busy) {
        val text = customQuestion.trim()
        val tooLong = text.codePointCount(0, text.length) > MaxQuestionLength
        val fieldError = if (tooLong) "问题最多 $MaxQuestionLength 个字符" else error.takeIf { submittingCustom }
        LazyColumn(Modifier.fillMaxWidth().imePadding(), contentPadding = PaddingValues(PageMargin),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                OutlinedTextField(customQuestion, { customQuestion = it; error = null }, Modifier.fillMaxWidth(),
                    label = { Text("自定义问题") }, enabled = !busy, maxLines = 4, isError = fieldError != null,
                    supportingText = fieldError?.let { message -> { Text(message) } },
                    shape = ControlShape, colors = fieldColors())
            }
            item {
                PrimaryButton(enabled = text.isNotBlank() && !tooLong && !busy, working = busy && submittingCustom,
                    modifier = Modifier.fillMaxWidth(), onClick = { selectQuestion(json("customQuestion" to text), custom = true) }) {
                    Text(if (replacing == null) "发起自定义问答" else "使用自定义问题")
                }
            }
            item { Text("推荐问题", style = MaterialTheme.typography.titleMedium) }
            if (!submittingCustom) error?.let { message -> item { Text(message, color = Terracotta) } }
            items(catalogue, key = { it.getInt("id") }) { entry ->
                TextButton(enabled = !busy, onClick = { selectQuestion(json("question" to entry.getInt("id"))) },
                    modifier = Modifier.heightIn(min = 48.dp)) { Text(entry.getString("text"), Modifier.fillMaxWidth()) }
            }
        }
    }
    withdraw?.let { id ->
        val label = if (active?.id != id) "撤回我的答案" else if (active.optBoolean("mine")) "撤回本轮" else "跳过问答"
        ConfirmDialog("$label？", label, onDismiss = { withdraw = null }, working = busy, error = error) {
            change("DELETE", id) { withdraw = null; if (openedQuestion == id) openedQuestion = null }
        }
    }
}

@Composable
private fun HistoryQuestion(row: JSONObject, open: () -> Unit) {
    val day = row.optString("created").take(10).let { runCatching { LocalDate.parse(it).monthDayLabel() }.getOrDefault("") }
    DetailButton(row.getString("question"), day, CalendarIcon, open = open)
}

@Composable
private fun QuestionAnswers(row: JSONObject) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ToolCard { Text(row.getString("question"), style = MaterialTheme.typography.titleLarge) }
        AnswerPanel("我的回答", row.getString("answer"))
        if (row.has("partnerAnswer")) AnswerPanel("对方的回答", row.getString("partnerAnswer"))
    }
}

@Composable
private fun AnswerPanel(label: String, answer: String) {
    ToolCard {
        Text(label, style = MaterialTheme.typography.titleMedium)
        Text(answer)
    }
}
