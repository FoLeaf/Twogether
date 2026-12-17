package app.couplespace.twogether

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
internal fun AccountScreen(repo: CoupleRepository, session: Session?) {
    var identity by rememberSaveable { mutableStateOf("") }
    var registering by rememberSaveable { mutableStateOf(false) }
    if (registering && session == null) {
        RegistrationScreen(repo, identity, onBack = { registering = false })
        return
    }
    var current by remember { mutableStateOf("") }
    var verifiedTemporary by remember { mutableStateOf<String?>(null) }
    var new by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var recovery by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val changing = session != null
    LaunchedEffect(changing) {
        current = ""
        error = ""
        if (!changing) verifiedTemporary = null
    }
    val temporary = verifiedTemporary ?: current
    val enabled = !busy && if (changing) temporary.isNotBlank() && validPassword(new) && new == again && new != temporary
        else current.isNotBlank() && identity.isNotBlank()
    val submit: () -> Unit = {
        if (enabled && !busy) {
            focus.clearFocus()
            busy = true
            scope.launch {
                try {
                    error = attempt(if (changing) "无法更新密码，请检查临时密码" else "用户名、邮箱或密码错误") {
                        if (changing) repo.changePassword(temporary, new)
                        else {
                            verifiedTemporary = current
                            repo.login(identity, current)
                        }
                    }.orEmpty()
                    if (!changing && error.isNotEmpty()) verifiedTemporary = null
                } finally {
                    busy = false
                }
            }
        }
    }
    val density = LocalDensity.current
    val keyboardOpen = WindowInsets.ime.getBottom(density) > 0
    val returnToLogin: () -> Unit = {
        if (!busy) {
            focus.clearFocus()
            verifiedTemporary = null
            new = ""
            again = ""
            scope.launch { repo.logout() }
        }
    }
    BackHandler(enabled = changing, onBack = returnToLogin)
    Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        val top = if (keyboardOpen || changing) 8.dp else 20.dp
        Column(Modifier.widthIn(max = 440.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = PageMargin).padding(top = top, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (session == null) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (!keyboardOpen) GardenScene(Modifier.fillMaxWidth().height(218.dp), active = true) {
                        Text(stringResource(R.string.app_name), Modifier.padding(top = 18.dp).semantics { heading() },
                            style = MaterialTheme.typography.headlineSmall)
                    } else Text(stringResource(R.string.app_name), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                }
                OutlinedTextField(identity, { identity = it; error = "" }, Modifier.fillMaxWidth().semantics {
                    contentType = ContentType.Username
                }, enabled = !busy, singleLine = true, label = { Text("用户名或邮箱") }, shape = ControlShape,
                    leadingIcon = { Icon(Icons.Outlined.Person, null) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Next), colors = fieldColors())
                PasswordField(current, { current = it; error = "" }, "密码", error.ifBlank { null }, enabled = !busy, onDone = submit)
            } else {
                IconButton(onClick = returnToLogin, enabled = !busy, modifier = Modifier.offset(x = (-12).dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回登录")
                }
                Text("设置新密码", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PersonMark(own = true)
                    Text(session.member.optString("displayName"), style = MaterialTheme.typography.titleLarge)
                }
                if (verifiedTemporary == null) PasswordField(current, { current = it; error = "" }, "临时密码", enabled = !busy)
                val newError = when {
                    new.isNotEmpty() && !validPassword(new) -> "新密码需至少 8 个字符，且最多 72 字节"
                    new.isNotEmpty() && new == temporary -> "新密码需与临时密码不同"
                    else -> null
                }
                PasswordField(new, { new = it; error = "" }, "新密码", newError, enabled = !busy, newPassword = true)
                val mismatch = again.isNotEmpty() && again != new
                PasswordField(again, { again = it; error = "" }, "确认新密码",
                    if (mismatch) "两次密码不同" else null, enabled = !busy, onDone = submit)
                if (error.isNotEmpty()) Text(error, color = Terracotta)
            }
            PrimaryButton(modifier = Modifier.fillMaxWidth().padding(top = 8.dp), working = busy, enabled = enabled, onClick = submit) {
                Text(if (changing) "保存密码" else "登录")
            }
            if (!changing) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { focus.clearFocus(); registering = true }, enabled = !busy) { Text("注册账号") }
                TextButton(onClick = { focus.clearFocus(); recovery = true }, enabled = !busy) { Text("忘记密码") }
            }
        }
    }
    if (recovery && !changing) ActionSheet({ recovery = false }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = PageMargin).padding(bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Text("联系管理员重置密码", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center)
            SecondaryButton(onClick = { recovery = false }, Modifier.fillMaxWidth()) { Text("返回登录") }
        }
    }
}

@Composable
private fun PasswordField(value: String, change: (String) -> Unit, label: String, error: String? = null,
                          enabled: Boolean = true, newPassword: Boolean = false, onDone: (() -> Unit)? = null) {
    var visible by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    OutlinedTextField(value, change, Modifier.fillMaxWidth().semantics {
        contentType = if (newPassword) ContentType.NewPassword else ContentType.Password
    }, enabled = enabled, label = { Text(label) }, singleLine = true, shape = ControlShape,
        leadingIcon = { Icon(Icons.Outlined.Lock, null) },
        isError = error != null, supportingText = error?.let { { Text(it) } },
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            IconButton(onClick = { visible = !visible }, enabled = enabled) {
                Icon(if (visible) HidePasswordIcon else ShowPasswordIcon, (if (visible) "隐藏" else "显示") + label)
            }
        }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password,
            imeAction = if (onDone == null) ImeAction.Next else ImeAction.Done),
        keyboardActions = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Next) }, onDone = { onDone?.invoke() }),
        colors = fieldColors())
}

internal fun validPassword(value: String) = value.isNotBlank() && value.codePointCount(0, value.length) >= 8 && value.encodeToByteArray().size <= 72

@Composable
private fun RegistrationScreen(repo: CoupleRepository, initial: String, onBack: () -> Unit) {
    var gender by rememberSaveable { mutableStateOf<Gender?>(null) }
    var username by rememberSaveable { mutableStateOf(initial.takeUnless { '@' in it }.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var invite by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val nameError = when {
        problem == "username_taken" -> "用户名已被使用"
        username.isNotEmpty() && !validUsername(username) -> usernameHint
        else -> null
    }
    val passwordError = if (password.isNotEmpty() && !validPassword(password))
        "密码需至少 8 个字符，且最多 72 字节" else null
    val mismatch = confirmation.isNotEmpty() && password != confirmation
    val valid = gender != null && username.isNotBlank() && nameError == null && validPassword(password) &&
        password == confirmation && invite.isNotBlank() && problem != "invalid_invite"
    val back: () -> Unit = { if (!busy) { focus.clearFocus(); onBack() } }
    val submit: () -> Unit = {
        if (valid && !busy) {
            focus.clearFocus()
            busy = true
            scope.launch {
                try {
                    repo.register(username, password, confirmation, invite, checkNotNull(gender))
                } catch (failure: ServerError) {
                    problem = when (failure.status) {
                        409 -> "username_taken"
                        429 -> "操作频繁，请稍后重试"
                        else -> when (failure.reasonCode()) {
                            "registration_disabled" -> "服务器暂未开放注册"
                            "invalid_invite" -> "invalid_invite"
                            "invalid_password" -> "请检查密码长度"
                            "password_mismatch" -> "两次密码不同"
                            else -> "注册失败，请稍后重试"
                        }
                    }
                } catch (_: java.io.IOException) {
                    problem = "未能确认注册结果，请检查网络或尝试登录"
                } finally { busy = false }
            }
        }
    }
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Header("注册账号", back = back)
        Column(Modifier.widthIn(max = 440.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = PageMargin, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            OutlinedTextField(username, { username = it; problem = "" }, Modifier.fillMaxWidth().semantics {
                contentType = ContentType.NewUsername
            }, label = { Text("用户名") }, singleLine = true, enabled = !busy, shape = ControlShape,
                leadingIcon = { Icon(Icons.Outlined.Person, null) }, isError = nameError != null,
                supportingText = nameError?.let { { Text(it) } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Next),
                colors = fieldColors())
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Gender.entries.forEach { choice ->
                    FilterChip(selected = gender == choice, enabled = !busy, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        onClick = { gender = choice }, leadingIcon = { RadioButton(gender == choice, null) },
                        label = { Text(choice.label) })
                }
            }
            PasswordField(password, { password = it; problem = "" }, "密码", passwordError, !busy, newPassword = true)
            PasswordField(confirmation, { confirmation = it; problem = "" }, "确认密码",
                if (mismatch) "两次密码不同" else null, !busy, newPassword = true)
            OutlinedTextField(invite, { invite = it; problem = "" }, Modifier.fillMaxWidth(), enabled = !busy,
                label = { Text("邀请码") }, singleLine = true, shape = ControlShape, colors = fieldColors(),
                leadingIcon = { Icon(RingsIcon, null) }, isError = problem == "invalid_invite",
                supportingText = if (problem == "invalid_invite") ({ Text("邀请码不正确") }) else null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }))
            if (problem !in setOf("", "invalid_invite", "username_taken")) Text(problem, color = Terracotta)
            PrimaryButton(onClick = submit, modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                working = busy, enabled = valid) { Text("注册") }
        }
    }
}

internal const val usernameHint = "汉字可用 2–32 位，纯英文或数字至少 3 位，可含 . _ -，请以汉字、字母或数字开头"
private val usernamePattern = Regex("[a-z0-9㐀-䶿一-鿿][a-z0-9㐀-䶿一-鿿_.-]{1,31}")
internal fun validUsername(value: String): Boolean {
    val name = value.trim().lowercase()
    return usernamePattern.matches(name) && (name.length >= 3 || name.any { it.code > 127 })
}

internal fun ServerError.reasonCode() = runCatching { org.json.JSONObject(detail).optString("code") }.getOrDefault("")
