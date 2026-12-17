package app.couplespace.twogether

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate

@Composable
internal fun SettingsScreen(repo: CoupleRepository, data: ScreenData, location: LiveLocation, locationState: LocationState, resumed: Boolean,
                            onBack: () -> Unit, openWidgets: () -> Unit,
                            onHeaderHeight: (Int) -> Unit, onLogout: () -> Unit) {
    val scope = rememberCoroutineScope()
    val paired = data.session?.readyForSpace == true
    var binding by rememberSaveable(data.session?.id) { mutableStateOf(false) }
    LaunchedEffect(paired) {
        if (paired && binding) {
            binding = false
            onBack()
        }
    }
    val space = data.items("spaces").firstOrNull()
    val start = space?.optString("started")?.takeIf(String::isNotBlank)?.let(LocalDate::parse)
    var choosingDate by rememberSaveable(space?.id) { mutableStateOf(false) }
    var choosingCover by rememberSaveable(space?.id) { mutableStateOf(false) }
    var dateError by rememberSaveable(space?.id) { mutableStateOf<String?>(null) }
    var savingDate by remember { mutableStateOf(false) }
    val updates = LocalAppUpdates.current
    val context = LocalContext.current
    val applicationName = stringResource(R.string.app_name)
    var exportPath by rememberSaveable { mutableStateOf<String?>(null) }
    var exportUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    var exportName by rememberSaveable { mutableStateOf("") }
    var exporting by remember { mutableStateOf(false) }
    var albumSettings by rememberSaveable { mutableStateOf(false) }
    if (albumSettings) AlbumSettings(repo,data) { albumSettings=false }
    var editingProfile by rememberSaveable { mutableStateOf(false) }
    if (editingProfile) data.session?.let { ProfileEditor(repo, it) { editingProfile = false } }
    val busy = exporting || exportPath != null
    var message by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    val document = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val file = exportPath?.let(::File)
        exportPath = null
        if (file != null && uri != null) scope.launch {
            exporting = true
            try {
                message = try {
                    attempt("保存失败，请重试") { repo.saveExport(file, uri) }.orEmpty()
                } catch (_: SecurityException) {
                    "无法写入此位置，请选择其他文件夹"
                }
                if (message.isEmpty()) {
                    val displayName = withContext(Dispatchers.IO) {
                        runCatching {
                            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                                if (it.moveToFirst()) it.getString(0) else null
                            }
                        }.getOrNull()
                    }
                    exportName = displayName ?: exportName
                    exportUri = uri
                }
            } finally {
                exporting = false
            }
        } else {
            file?.delete()
            exporting = false
        }
    }
    BackHandler(onBack = { if (!busy) onBack() })
    Column(Modifier.fillMaxSize().gardenEntry(Unit, distance = 40, duration = 280)) {
        Box(Modifier.onSizeChanged { onHeaderHeight(it.height) }) {
            Header("设置", back = { if (!busy) onBack() })
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = PageMargin, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp)) {
            val appearance = LocalGarden.current
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { editingProfile = true }, enabled = !busy, modifier = Modifier.size(60.dp)) {
                    GardenAvatar(true, Modifier.size(60.dp))
                }
                if (paired) {
                    Icon(RingsIcon, null, Modifier.padding(horizontal = 12.dp), tint = Rose)
                    GardenAvatar(false, Modifier.size(60.dp))
                }
            }
            data.session?.let { session ->
                val name = LocalPortraits.current.me.name
                Text(listOfNotNull(name, session.gender?.label).joinToString(" · "),
                    Modifier.fillMaxWidth(), textAlign = TextAlign.Center, style = LetterStyle)
                TextButton(onClick = { editingProfile = true }, enabled = !busy,
                    modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("编辑资料") }
                MyUid(session.id)
            }
            if (!paired) SettingsGroup("伴侣") {
                val status = when {
                    data.pairing.incoming.isNotEmpty() -> "收到邀请"
                    data.pairing.outgoing != null -> "等待确认"
                    else -> null
                }
                SettingsAction("绑定伴侣", RingsIcon, value = status) { binding = true }
            }
            if (paired) SettingsGroup("我们之间") {
                SettingsAction("恋爱开始日", CalendarIcon, !busy && space != null,
                    value = start?.toString()?.replace('-', '.') ?: "未设置") {
                    dateError = null
                    choosingDate = true
                }
                HorizontalDivider(color = Line)
                SettingsAction("恋爱天数背景", PictureIcon, !busy && space != null,
                    value = if (space?.filenames("cover").isNullOrEmpty()) "花园" else "共同照片") {
                    choosingCover = true
                }
            }
            if (paired) SettingsGroup("位置与后台运行") {
                SharingControls(location, locationState)
                HorizontalDivider(color = Line)
                val exempt = remember(resumed) {
                    context.getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
                }
                var guide by rememberSaveable { mutableStateOf(false) }
                SettingsAction("电池优化", Icons.Outlined.Settings, value = if (exempt) "不受限制" else "去设置") {
                    guide = true
                }
                if (guide) {
                    val appName = context.applicationInfo.loadLabel(context.packageManager)
                    AlertDialog(onDismissRequest = { guide = false }, title = { Text("允许后台运行") },
                        text = { Text("在电池优化列表中选择「所有应用」，找到「$appName」，选择「不优化」或「不受限制」。") },
                        confirmButton = { TextButton({
                            guide = false
                            try { context.startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                            catch (_: ActivityNotFoundException) { context.openAppSettings() }
                        }) { Text("打开电池设置") } },
                        dismissButton = { TextButton({ guide = false }) { Text("取消") } })
                }
            }
            SettingsGroup("花园主题") {
                Segments(GardenMode.entries, appearance.mode, appearance::select, enabled = !busy) { it.label }
            }
            if (paired) SettingsGroup("通知") {
                Toggle("新消息通知", data.chatNotifications, icon = BellIcon) { scope.launch { repo.setting("chat", it) } }
                HorizontalDivider(color = Line)
                Toggle("特别日提醒", data.dateNotifications, icon = CalendarIcon) { scope.launch { repo.setting("dates", it) } }
                HorizontalDivider(color = Line)
                SettingsAction("打开系统通知设置", Icons.Outlined.Settings) {
                    context.startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName))
                }
            }
            val startExport: () -> Unit = {
                exporting = true
                message = ""
                scope.launch {
                    val failure = try {
                        attempt("导出失败，请检查连接后重试") { exportPath = repo.prepareExport().path }
                    } finally {
                        exporting = false
                    }
                    if (failure == null) {
                        exportName = "$applicationName-${LocalDate.now()}.zip"
                        try {
                            document.launch(exportName)
                        } catch (_: ActivityNotFoundException) {
                            exportPath?.let { File(it).delete() }
                            exportPath = null
                            message = "无法打开系统文件选择器"
                        }
                    } else {
                        message = failure
                    }
                }
            }
            if (paired) SettingsGroup("数据") {
                SettingsAction("相册与存储", PictureIcon, enabled = !busy) { albumSettings=true }
                SettingsAction("导出共同记录", DownloadIcon, enabled = !busy, open = startExport)
                if (message.isNotEmpty() && exportUri == null) Text(message, color = Terracotta)
            }
            if (paired) SettingsGroup("桌面") {
                SettingsAction("桌面小组件", PictureIcon, enabled = !busy, open = openWidgets)
            }
            if (Build.VERSION.SDK_INT >= 33) SettingsGroup("外观") {
                Toggle("玻璃折射效果", data.glass) { scope.launch { repo.setting("glass", it) } }
            }
            SettingsGroup("应用") {
                SettingsAction("检查更新", DownloadIcon, enabled = !busy, open = updates::check)
            }
            TextButton(enabled = !busy, onClick = { confirm = true }, colors = ButtonDefaults.textButtonColors(contentColor = Terracotta)) {
                Text("退出登录")
            }
        }
    }
    if (binding && !paired) data.session?.let { PairingSheet(repo, it.id, data.pairing) { binding = false } }
    if (choosingDate && space != null) {
        val today = LocalDate.now()
        DateSheet("恋爱开始日", start ?: today, max = today, onDismiss = { choosingDate = false },
            working = savingDate, error = dateError) { selected ->
            dateError = null
            savingDate = true
            scope.launch {
                try {
                    dateError = attempt("日期保存失败，请重试") {
                        repo.save("spaces", json("started" to selected.toString()), space.id)
                    }
                    if (dateError == null) choosingDate = false
                } finally {
                    savingDate = false
                }
            }
        }
    }
    if (choosingCover && space != null) {
        SharedCoverSheet(repo, data, space, start, LocalDate.now()) { choosingCover = false }
    }
    if (exporting) ActionSheet(onDismiss = {}, dismissEnabled = false) {
        Column(Modifier.fillMaxWidth().padding(horizontal = PageMargin).padding(bottom = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            CircularProgressIndicator(Modifier.size(32.dp), strokeWidth = 3.dp)
            Text("正在导出…", Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleLarge)
        }
    }
    exportUri?.let { uri ->
        val done = { exportUri = null; message = "" }
        ActionSheet(done) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = PageMargin).padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(48.dp).background(Blush, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Check, null, tint = Rose)
                }
                Text("导出完成", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                Text(exportName, color = Muted, textAlign = TextAlign.Center)
                ToolCard {
                    listOf(ChatIcon to "聊天与特别日", CalendarIcon to "日记与相册",
                        CoupleIcon to "小事与回忆", Icons.Outlined.LocationOn to "已公开问答与照片位置").forEachIndexed { index, (icon, label) ->
                        if (index > 0) HorizontalDivider(color = Line)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(icon, null, Modifier.size(20.dp), tint = Muted)
                            Text(label, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                if (message.isNotEmpty()) Text(message, color = Terracotta)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SecondaryButton(modifier = Modifier.weight(1f), onClick = {
                        try {
                            val viewFile = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/zip")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            if (viewFile.resolveActivity(context.packageManager) == null) {
                                message = "此设备没有可打开 ZIP 的应用"
                            } else {
                                message = ""
                                val chooser = Intent.createChooser(viewFile, "打开文件")
                                if (Build.VERSION.SDK_INT >= 29) {
                                    chooser.putExtra(Intent.EXTRA_AUTO_LAUNCH_SINGLE_CHOICE, false)
                                }
                                context.startActivity(chooser)
                            }
                        } catch (_: ActivityNotFoundException) {
                            message = "此设备没有可打开 ZIP 的应用"
                        } catch (_: SecurityException) {
                            message = "无法打开文件，请从文件管理器打开"
                        }
                    }) { Text("打开文件") }
                    PrimaryButton(onClick = done, modifier = Modifier.weight(1f)) { Text("完成") }
                }
            }
        }
    }
    if (confirm) ConfirmDialog("退出登录并清除此设备的离线数据？", "退出登录", onDismiss = { confirm = false }) {
        confirm = false
        scope.launch { repo.logout(); onLogout() }
    }
}

@Composable
private fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.semantics { heading() }, color = Muted, style = MaterialTheme.typography.titleMedium)
        Surface(Modifier.fillMaxWidth(), shape = Panel, color = Paper, border = BorderStroke(1.dp, Line)) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 2.dp), content = content)
        }
    }
}

@Composable
private fun SettingsAction(label: String, icon: ImageVector, enabled: Boolean = true, value: String? = null, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(enabled = enabled, role = Role.Button, onClick = open),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = if (enabled) Ink else Muted)
        Text(label, Modifier.weight(1f), color = if (enabled) Ink else Muted)
        if (value != null) Text(value, color = Muted, style = MaterialTheme.typography.labelLarge)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Muted)
    }
}
