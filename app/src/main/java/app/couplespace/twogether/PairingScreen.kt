package app.couplespace.twogether

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.IOException

internal data class PairRequest(val id: String, val uid: String, val name: String)

internal data class PairingState(
    val incoming: List<PairRequest> = emptyList(),
    val outgoing: PairRequest? = null,
) {
    companion object {
        fun from(json: JSONObject): PairingState {
            fun request(row: JSONObject) = PairRequest(row.id, row.getString("uid"), row.getString("name"))
            return PairingState(json.getJSONArray("incoming").objects().map(::request),
                json.optJSONObject("outgoing")?.let(::request))
        }
    }
}

internal fun validPartnerUid(uid: String) = Regex("[a-z0-9]{15}").matches(uid)

@Composable
internal fun MyUid(uid: String) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center) {
        Text("我的 UID  $uid", color = Muted, style = MaterialTheme.typography.bodyMedium)
        IconButton(onClick = {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("UID", uid))
            if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, "UID 已复制", Toast.LENGTH_SHORT).show()
        }) { Icon(CopyIcon, "复制我的 UID", tint = Rose, modifier = Modifier.size(20.dp)) }
    }
}

@Composable
internal fun PairingObserver(repo: CoupleRepository, session: Session?, resumed: Boolean) {
    if (!resumed || session == null || session.mustChange || session.gender == null || session.space.isNotEmpty()) return
    LaunchedEffect(session.id) {
        while (true) {
            try {
                repo.pairing(session.id)
            } catch (_: IOException) {
                delay(5000)
            }
            delay(5000)
        }
    }
}

@Composable
internal fun UnpairedHome(repo: CoupleRepository, data: ScreenData, resumed: Boolean, settings: () -> Unit) {
    val session = data.session ?: return
    val scope = rememberCoroutineScope()
    var binding by rememberSaveable(session.id) { mutableStateOf(false) }
    var skipping by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val onboarding = session.pairingStage == "start"
    val skip: () -> Unit = {
        if (!skipping) {
            skipping = true
            scope.launch {
                try {
                    error = attempt("跳过失败，请重试") { repo.pairing(session.id, "skip") }
                } finally { skipping = false }
            }
        }
    }
    if (onboarding) BackHandler(onBack = skip)
    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Header(if (onboarding) "绑定伴侣" else stringResource(R.string.app_name)) {
            if (onboarding) TextButton(onClick = skip, enabled = !skipping) { Text("跳过") }
            else IconButton(onClick = settings) { Icon(Icons.Outlined.Settings, "设置") }
        }
        Column(Modifier.widthIn(max = 440.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = PageMargin, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            GardenScene(Modifier.fillMaxWidth().height(if (onboarding) 162.dp else 224.dp), active = resumed && !binding) {}
            MyUid(session.id)
            if (onboarding) PairingForm(repo, session.id, data.pairing)
            else {
                val count = data.pairing.incoming.size
                data.pairing.outgoing?.let { Text("等待 ${it.name} 确认", style = LetterStyle) }
                PrimaryButton(modifier = Modifier.fillMaxWidth(), onClick = { binding = true }) {
                    Text(when {
                        count > 0 -> "查看绑定邀请（$count）"
                        data.pairing.outgoing != null -> "查看已发邀请"
                        else -> "绑定伴侣"
                    })
                }
            }
            error?.let { Text(it, color = Terracotta) }
        }
    }
    if (binding) PairingSheet(repo, session.id, data.pairing) { binding = false }
}

@Composable
internal fun PairingSheet(repo: CoupleRepository, owner: String, state: PairingState, close: () -> Unit) {
    PanelSheet("绑定伴侣", close) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = PageMargin)
            .padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            MyUid(owner)
            PairingForm(repo, owner, state)
        }
    }
}

@Composable
private fun PairingForm(repo: CoupleRepository, owner: String, state: PairingState) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var input by rememberSaveable(owner) { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<PairRequest?>(null) }
    var busy by remember { mutableStateOf(false) }
    val uid = input.trim().lowercase()
    val validation = when {
        uid == owner -> "不能绑定自己的 UID"
        uid.isNotEmpty() && !validPartnerUid(uid) -> "请填写完整的 15 位 UID"
        else -> null
    }
    fun send(action: String, value: String) {
        if (busy) return
        focus.clearFocus()
        error = null
        busy = true
        scope.launch {
            try {
                repo.pairing(owner, action, value)
                input = ""
            } catch (failure: ServerError) {
                error = when {
                    failure.status == 404 -> if (action == "invite") "找不到这个 UID" else "邀请已失效"
                    failure.status == 429 -> "操作频繁，请稍后重试"
                    failure.reasonCode() == "incoming" -> "对方已发来邀请，请直接确认"
                    failure.reasonCode() == "pending" -> "请先撤回之前的邀请"
                    failure.reasonCode() == "unavailable" -> "对方暂时无法绑定"
                    else -> "绑定状态已变化，请刷新"
                }
            } catch (_: IOException) {
                error = "连接失败，请重试"
            } finally { busy = false }
        }
    }
    state.incoming.forEach { request ->
        LetterCard {
            Text("${request.name} 邀请你绑定伴侣", style = MaterialTheme.typography.titleMedium)
            Text("UID  ${request.uid}", color = Muted)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SecondaryButton(onClick = { send("decline", request.id) }, Modifier.weight(1f), enabled = !busy) { Text("拒绝") }
                PrimaryButton(onClick = { confirm = request }, Modifier.weight(1f), enabled = !busy) { Text("接受邀请") }
            }
        }
    }
    val sent = state.outgoing
    if (sent == null) {
        val ready = uid.isNotBlank() && validation == null && !busy
        OutlinedTextField(input, { input = it; error = null }, Modifier.fillMaxWidth(), singleLine = true,
            enabled = !busy, label = { Text("伴侣 UID") }, leadingIcon = { Icon(RingsIcon, null) },
            isError = validation != null, supportingText = validation?.let { { Text(it) } },
            shape = ControlShape, colors = fieldColors(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (ready) send("invite", uid) }))
        PrimaryButton(onClick = { send("invite", uid) }, modifier = Modifier.fillMaxWidth(), enabled = ready,
            working = busy) { Text("发送绑定邀请") }
    } else {
        LetterCard {
            Text("等待 ${sent.name} 确认", style = LetterStyle)
            Text("UID  ${sent.uid}", color = Muted)
            TextButton(onClick = { send("cancel", sent.id) }, enabled = !busy) { Text("撤回邀请") }
        }
    }
    error?.let { Text(it, color = Terracotta) }
    confirm?.let { request ->
        ConfirmDialog("与 ${request.name} 绑定并创建双人空间？", "确认绑定", { confirm = null }, destructive = false) {
            confirm = null
            send("accept", request.id)
        }
    }
}
