package app.couplespace.twogether

import android.Manifest
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.IOException

internal class ExchangeSend(val label: String, val enabled: Boolean, val error: String?, val request: () -> Unit)

@Composable
internal fun exchangeSend(label: String, location: LiveLocation, visible: Boolean,
                          send: suspend (JSONObject) -> Unit): ExchangeSend {
    var requested by rememberSaveable { mutableStateOf(false) }
    var confirming by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.any { it }) requested = true else error = "发送位置需要定位权限"
    }
    LaunchedEffect(visible, requested) {
        if (visible && requested) {
            busy = true
            try {
                val coordinates = try {
                    location.currentPoint()
                } catch (_: SecurityException) {
                    error = "发送位置需要定位权限"
                    return@LaunchedEffect
                } catch (_: IOException) {
                    error = "定位失败，请重试"
                    return@LaunchedEffect
                }
                error = attempt("位置未发送，请重试") { send(coordinates) }
            } finally {
                requested = false
                busy = false
            }
        }
    }
    if (confirming) ConfirmDialog("双方发送后可互看位置", "发送我的位置", onDismiss = { confirming = false }, destructive = false,
        confirm = {
            confirming = false
            error = null
            if (location.hasPermission()) requested = true
            else permissions.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        })
    return ExchangeSend(if (busy) "正在发送位置" else label, !busy && !requested, error) { confirming = true }
}

@Composable
internal fun SendExchangeLocation(label: String, location: LiveLocation, visible: Boolean, send: suspend (JSONObject) -> Unit) {
    val action = exchangeSend(label, location, visible, send)
    TextButton(enabled = action.enabled, onClick = action.request) { Text(action.label) }
    action.error?.let { Text(it, color = Terracotta) }
}

@Composable
internal fun LocationExchangeCard(repo: CoupleRepository, location: LiveLocation, message: JSONObject, mine: Boolean, visible: Boolean) {
    val scope = rememberCoroutineScope()
    val storedState = message.optString("locationState")
    var responseState by remember(message.id, storedState) { mutableStateOf<String?>(null) }
    val state = responseState ?: storedState
    var working by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var point by remember { mutableStateOf<SharedPoint?>(null) }
    var viewing by remember { mutableStateOf(false) }
    var statusError by remember { mutableStateOf(false) }
    var statusAttempt by remember { mutableIntStateOf(0) }
    val shownPoint = point
    LaunchedEffect(message.id, storedState, visible, statusAttempt) {
        if (visible && storedState in listOf("waiting", "unlocked")) {
            val before = SystemClock.elapsedRealtime()
            var deadline: Long? = null
            statusError = attempt("位置状态未能更新") {
                val response = repo.exchangeLocation("${message.id}/status", "GET")
                responseState = response.getString("state")
                if (response.has("remaining")) deadline = before + response.getLong("remaining")
            } != null
            deadline?.let {
                delay((it - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                if (responseState != "withdrawn") responseState = "expired"
            }
        }
    }
    LaunchedEffect(visible, shownPoint, state) {
        if (!visible || state != "unlocked") {
            point = null
            viewing = false
        } else if (shownPoint != null) {
            delay((shownPoint.freshUntil - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            point = null
            responseState = "expired"
        }
    }
    val send = exchangeSend("发送我的位置", location, visible) { coordinates ->
        responseState = repo.exchangeLocation(message.id, "PUT", coordinates).getString("state")
    }
    val exchangeActive = state == "waiting" || state == "unlocked"
    if (statusError && exchangeActive) {
        ChatCard(Icons.Outlined.LocationOn, "交换位置", subtitle = "位置状态暂不可用",
            actions = { ChatCardAction("重试", onClick = { statusAttempt++ }) })
        return
    }
    val failure = (error ?: send.error).takeIf { exchangeActive }
    val actions: (@Composable () -> Unit)? = when (state) {
        "waiting" -> if (mine) ({
            ChatCardAction(working.ifEmpty { "撤回" }, enabled = working.isEmpty(), onClick = {
                working = "正在撤回"
                scope.launch {
                    try {
                        error = attempt("撤回失败，请重试") {
                            responseState = repo.exchangeLocation(message.id, "DELETE").getString("state")
                        }
                    } finally {
                        working = ""
                    }
                }
            })
        }) else ({
            ChatCardAction(send.label, primary = true, enabled = send.enabled, onClick = send.request)
        })
        "unlocked" -> ({
            ChatCardAction(working.ifEmpty { "查看位置" }, primary = true, enabled = working.isEmpty(), onClick = {
                working = "正在加载位置"
                scope.launch {
                    try {
                        val before = SystemClock.elapsedRealtime()
                        error = attempt("位置未能打开，请重试") {
                            val response = repo.exchangeLocation(message.id, "GET")
                            responseState = response.getString("state")
                            response.optJSONObject("point")?.let {
                                point = SharedPoint(it.getDouble("latitude"), it.getDouble("longitude"), it.getDouble("accuracy"),
                                    it.getBoolean("approximate"), 0, before + response.getLong("remaining"))
                                viewing = true
                            }
                        }
                    } finally {
                        working = ""
                    }
                }
            })
        })
        else -> null
    }
    ChatCard(
        icon = Icons.Outlined.LocationOn,
        title = when (state) {
            "waiting" -> "交换位置"
            "unlocked" -> "位置已交换"
            "withdrawn" -> "位置邀请已撤回"
            else -> "位置已过期"
        },
        subtitle = "对方邀请交换位置".takeIf { state == "waiting" && !mine },
        status = if (state == "waiting") if (mine) "等待对方" else "待回应" else null,
        statusAlert = state == "waiting" && !mine,
        muted = !exchangeActive,
        body = if (failure == null) null else ({
            Text(failure, color = Terracotta, style = MaterialTheme.typography.bodySmall)
        }),
        actions = actions,
    )
    if (viewing && visible) ActionSheet(onDismiss = { viewing = false; point = null }, sheetGesturesEnabled = false) {
            Header("对方位置", back = { viewing = false; point = null })
            Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()).padding(PageMargin),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (shownPoint == null || state == "expired") Text("位置已过期")
                else {
                    PartnerMap(shownPoint, Modifier.fillMaxWidth().height(252.dp).clip(Panel))
                    if (shownPoint.approximate) Text("大致位置", color = Muted)
                }
            }
    }
}
