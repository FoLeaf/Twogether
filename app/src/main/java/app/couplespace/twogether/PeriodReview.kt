package app.couplespace.twogether

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate

@Composable
internal fun PeriodCardDetails(kind: String, payload: JSONObject, showQuizScore: Boolean = true) {
    val content = periodCardContent(kind, payload, showQuizScore)
    content.text?.let { Text(it) }
    for ((_, label, value) in content.details + content.notes) {
        Text("$label · $value", color = Muted)
    }
    content.quizScore?.let { Text(it, color = Muted) }
}

@Composable
internal fun PeriodReview(repo: CoupleRepository, id: String, today: LocalDate, close: () -> Unit, changed: (String) -> Unit,
                          cardSent: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var card by remember { mutableStateOf<JSONObject?>(null) }
    var reject by rememberSaveable { mutableStateOf(false) }
    var setup by rememberSaveable { mutableStateOf(false) }
    var reselect by rememberSaveable { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(id, reload) {
        busy = true
        try {
            error = periodAttempt("卡片未能加载，请重试") { card = repo.periodCard(id, "GET") }
        } finally { busy = false }
    }
    val kind = card?.optString("kind").orEmpty()
    val state = card?.optString("state").orEmpty()
    val payload = card?.optJSONObject("payload") ?: json()
    val actionable = card?.optBoolean("actionable") == true
    fun respond(body: JSONObject, done: (JSONObject) -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                error = periodAttempt("处理未完成，请重试") {
                    val result = repo.periodCard(id, "PUT", body)
                    card = result
                    done(result)
                }
            } finally { busy = false }
        }
    }
    fun complete(body: JSONObject) = respond(body) { result ->
        if (result.optString("state") != "revoked") {
            close()
            changed(kind)
        }
    }
    if (kind == "quiz" && (actionable || state == "accepted")) {
        PeriodQuiz(today, state, payload, busy, error, close = close, answer = { step, answer ->
            respond(json("step" to step, "answer" to answer)) {}
        }, quit = { complete(json("action" to "quit")) }, finish = { cardSent(card?.optString("receipt").orEmpty().ifBlank { id }) })
        return
    }
    if (kind == "setup" && actionable && setup) {
        PeriodSetup(today, busy, error, close = { setup = false }, title = if (state == "submitted") "核对代填资料" else "填写开通资料",
            finalLabel = if (state == "submitted") "接受并开通" else "提交",
            initial = payload.takeIf { state == "submitted" }) { form ->
            if (state == "submitted") complete(form.put("accept", true))
            else complete(form.put("action", "submit"))
        }
        return
    }
    if (kind == "performance" && actionable && reselect) {
        PeriodFieldEditor("performance", "", busy, error, close = { reselect = false }, title = "重选伴侣表现",
            allowClear = false) { complete(json("accept" to true, "value" to it)) }
        return
    }
    ActionSheet(close, dismissEnabled = !busy) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(PageMargin),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(if (reject) "拒绝这条${periodCardTitle(kind, payload)}？" else periodCardTitle(kind, payload),
                style = MaterialTheme.typography.titleLarge)
            if (card == null && busy) CircularProgressIndicator()
            if (state == "revoked") Text("这张卡片已失效", color = Muted)
            else if (!reject) PeriodCardDetails(kind, payload, showQuizScore = state == "accepted")
            if (state == "accepted") Text(if (kind == "performance") "已确认" else "已接受", color = Muted)
            if (state == "rejected") Text("已拒绝", color = Muted)
            if (kind == "setup" && !actionable && state == "submitted") Text("等待记录人确认", color = Muted)
            if (actionable && state in listOf("waiting", "submitted")) {
                if (reject) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SecondaryButton(onClick = { reject = false }, modifier = Modifier.weight(1f), enabled = !busy) { Text("返回") }
                        PrimaryButton(onClick = { complete(json("accept" to false)) }, modifier = Modifier.weight(1f), working = busy) { Text("确认拒绝") }
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (kind == "performance") SecondaryButton(onClick = { reselect = true }, modifier = Modifier.weight(1f), enabled = !busy) {
                            Text("重选")
                        } else if (kind != "setup" || state == "submitted") {
                            SecondaryButton(onClick = { reject = true }, modifier = Modifier.weight(1f), enabled = !busy) { Text("拒绝") }
                        }
                        PrimaryButton(onClick = {
                            if (kind == "setup") setup = true else complete(json("accept" to true))
                        }, modifier = Modifier.weight(1f), working = busy) {
                            Text(when (kind) {
                                "performance" -> "确认"
                                "setup" -> if (state == "submitted") "核对资料" else "开始填写"
                                "request" -> "接受"
                                else -> "接受并记录"
                            })
                        }
                    }
                }
            }
            error?.let { Text(it, color = Terracotta) }
            if (card == null && !busy) TextButton(onClick = { reload++ }) { Text("重试") }
        }
    }
}

@Composable
private fun PeriodQuiz(today: LocalDate, state: String, payload: JSONObject, busy: Boolean, error: String?,
                       close: () -> Unit, answer: (Int, String) -> Unit, quit: () -> Unit, finish: () -> Unit) {
    val checks = payload.optJSONArray("checks")
    val answered = checks?.length() ?: 0
    var sentFrom by rememberSaveable { mutableIntStateOf(-1) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var confirmExit by rememberSaveable { mutableStateOf(false) }
    val showingResult = sentFrom >= 0 && answered > sentFrom
    val question = (if (showingResult) sentFrom else answered).coerceIn(0, 2)
    var value by rememberSaveable(question) { mutableStateOf("") }
    val done = state == "accepted" && !showingResult
    EditorSheet("周期三题", busy, done || showingResult || value.isNotBlank(), close = {
        if (state == "accepted") close() else confirmExit = true
    }, saveLabel = when {
        done -> "看结果"
        showingResult -> if (answered == 3) "完成" else "下一题"
        else -> "提交"
    }, save = {
        when {
            done || (showingResult && answered == 3) -> finish()
            showingResult -> { sentFrom = -1; value = "" }
            else -> { sentFrom = question; answer(question, value) }
        }
    }) {
        if (done) PeriodCardDetails("quiz", payload)
        else {
            Text(listOf("最近一次经期从哪天开始？", "周期通常是多少天？", "经期通常持续几天？")[question],
                style = MaterialTheme.typography.titleLarge)
            if (showingResult) {
                Text(if (checks?.optBoolean(sentFrom) == true) "答对了" else "答错了", color = SelectedInk)
            } else DetailButton("第 ${question + 1} 题", if (value.isEmpty()) "选择答案" else if (question == 0) value else "$value 天",
                CalendarIcon, !busy) { choosing = true }
        }
        error?.let { Text(it, color = Terracotta) }
    }
    if (choosing && question == 0) DateSheet("最近一次开始日", today, max = today, onDismiss = { choosing = false }, preselect = false) {
        value = it.toString()
        choosing = false
    }
    if (choosing && question > 0) PeriodNumberSheet("天数", 1..366,
        value.toIntOrNull() ?: if (question == 1) 28 else 5, close = { choosing = false }) {
        value = it.toString()
        choosing = false
    }
    if (confirmExit) ConfirmDialog("结束这次答题？", label = "结束", onDismiss = { confirmExit = false }, working = busy,
        error = error, confirm = quit)
}
