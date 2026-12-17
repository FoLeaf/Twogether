package app.couplespace.twogether

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun Context.openAppSettings() {
    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
}

internal fun SharedPoint.updatedLabel(): String = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())
    .format(Instant.ofEpochMilli(updated))

@Composable
internal fun SharingControls(location: LiveLocation, state: LocationState) {
    val context = LocalContext.current
    var denied by rememberSaveable { mutableStateOf(false) }
    var backgroundPrompt by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        denied = !location.hasPermission()
        location.setSharing(!denied)
    }
    val background = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        location.refreshPermissions()
    }
    fun enable() {
        if (location.hasPermission()) location.setSharing(true)
        else permission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
    }
    fun settings() {
        try { context.openAppSettings() }
        catch (_: ActivityNotFoundException) { error = "请从系统设置打开应用权限" }
    }
    Toggle("向伴侣共享位置", state.enabled, icon = Icons.Outlined.LocationOn) {
        if (it) enable() else location.setSharing(false)
    }
    if (denied && !location.hasPermission()) {
        DetailButton("位置权限", "前往设置") { settings() }
    } else if (state.enabled && !state.authorized) {
        DetailButton("允许向伴侣共享位置", if (location.hasPermission()) "确认" else "授权") { enable() }
    }
    if (state.sharing) {
        HorizontalDivider(color = Line)
        DetailButton("后台每小时更新", if (state.background) "已允许" else "去授权") {
            if (state.background) settings() else backgroundPrompt = true
        }
        state.error?.let { Text(it, color = Terracotta, style = MaterialTheme.typography.bodySmall) }
    }
    error?.let { Text(it, color = Terracotta) }
    if (backgroundPrompt) {
        val label = if (Build.VERSION.SDK_INT >= 30) context.packageManager.backgroundPermissionOptionLabel else "始终允许"
        AlertDialog(onDismissRequest = { backgroundPrompt = false }, title = { Text("允许后台更新位置？") },
            text = { Text("在位置权限中选择「$label」，离开应用后也能每小时向伴侣更新一次位置。") },
            confirmButton = { TextButton({
                backgroundPrompt = false
                if (Build.VERSION.SDK_INT >= 30) settings()
                else if (Build.VERSION.SDK_INT == 29) background.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }) { Text("继续") } },
            dismissButton = { TextButton({ backgroundPrompt = false }) { Text("暂不") } })
    }
}

@Composable
internal fun LocationScreen(repo: CoupleRepository, data: ScreenData, location: LiveLocation, state: LocationState,
                            resumed: Boolean, back: () -> Unit) {
    val exchangeId = rememberSaveable { newId() }
    var sharing by rememberSaveable { mutableStateOf(false) }
    FullPage(back) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(systemInsets)) {
            Header("双人地图", back = back, action = {
                TextButton(onClick = { sharing = true }) { Text(if (state.sharing) "共享中" else "位置共享") }
            })
            CoupleMap(repo, data, location, if (resumed) state else LocationState(), resumed, Modifier.weight(1f).fillMaxWidth())
        }
    }
    if (sharing) PanelSheet("位置共享", close = { sharing = false }) {
        Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = PageMargin, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ToolCard {
                SharingControls(location, state)
                HorizontalDivider(color = Line)
                val peer = state.partner?.point
                Text(when {
                    peer != null -> "伴侣" + (if (peer.approximate) "大致位置" else "位置") + " · ${peer.updatedLabel()} 更新"
                    state.partner != null -> "等待伴侣更新位置"
                    else -> "伴侣未共享位置"
                }, color = Muted)
            }
            SendExchangeLocation("互换一次位置", location, resumed) { coordinates ->
                repo.exchangeLocation(exchangeId, "POST", coordinates)
                back()
            }
        }
    }
}
