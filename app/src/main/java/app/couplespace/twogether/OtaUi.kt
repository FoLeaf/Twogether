package app.couplespace.twogether

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File

internal val LocalAppUpdates = staticCompositionLocalOf<AppUpdates> { error("Missing app updates") }
internal class OtaFileProvider : FileProvider()

@Composable
internal fun OtaHost(updates: AppUpdates, resumed: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalAppUpdates provides updates, content = content)
    val context = LocalContext.current
    val prompt by updates.prompt.collectAsStateWithLifecycle()
    var requestingVersion by rememberSaveable { mutableLongStateOf(0L) }
    var returnedFromSettings by rememberSaveable { mutableStateOf(false) }
    val sourceSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        returnedFromSettings = true
    }
    val handOff: (File) -> Boolean = { openInstaller(context, it) }
    LaunchedEffect(returnedFromSettings, resumed) {
        if (resumed && returnedFromSettings) {
            if (requestingVersion != 0L) {
                updates.sourceSettingsReturned(requestingVersion, context.packageManager.canRequestPackageInstalls(), handOff)
            }
            requestingVersion = 0L
            returnedFromSettings = false
        }
    }
    prompt?.let { state ->
        OtaDialog(state, updates) {
            if (context.packageManager.canRequestPackageInstalls()) updates.install(handOff)
            else {
                try {
                    requestingVersion = checkNotNull(state.release).versionCode
                    sourceSettings.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.fromParts("package", context.packageName, null)))
                } catch (_: ActivityNotFoundException) {
                    requestingVersion = 0L
                    updates.authorizationDenied()
                } catch (_: SecurityException) {
                    requestingVersion = 0L
                    updates.authorizationDenied()
                }
            }
        }
    }
}

@Composable
private fun OtaDialog(prompt: UpdatePrompt, updates: AppUpdates, install: () -> Unit) {
    val context = LocalContext.current
    val release = prompt.release
    val phase = prompt.phase
    val ready = prompt.complete
    val status = when (phase) {
        UpdatePhase.CHECKING -> "正在检查更新…"
        UpdatePhase.CURRENT -> "已是最新版"
        UpdatePhase.FAILED -> null
        UpdatePhase.DOWNLOADING -> {
            val received = Formatter.formatShortFileSize(context, prompt.received)
            val total = Formatter.formatShortFileSize(context, checkNotNull(release).sizeBytes)
            "$received / $total"
        }
        UpdatePhase.VERIFYING -> "正在校验安装包…"
        UpdatePhase.CANCELING -> "正在取消下载…"
        UpdatePhase.OFFER -> if (ready) "下载完成" else null
    }
    val confirm: Pair<String, () -> Unit>? = when (phase) {
        UpdatePhase.OFFER -> when {
            ready -> "安装更新" to install
            prompt.received > 0 -> "继续下载" to updates::download
            else -> "下载" to updates::download
        }
        UpdatePhase.FAILED -> "重试" to updates::check
        UpdatePhase.CURRENT -> "完成" to updates::dismiss
        UpdatePhase.DOWNLOADING -> "取消下载" to updates::cancelDownload
        else -> null
    }
    val dismiss: Pair<String, () -> Unit>? = when (phase) {
        UpdatePhase.CHECKING, UpdatePhase.FAILED -> "关闭" to updates::dismiss
        UpdatePhase.OFFER -> "稍后" to updates::dismiss
        else -> null
    }

    AlertDialog(
        onDismissRequest = updates::dismiss,
        title = { Text(release?.let { "版本 ${it.versionName}" } ?: "检查更新") },
        text = {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (release != null) {
                    if (phase != UpdatePhase.DOWNLOADING) Text(Formatter.formatShortFileSize(context, release.sizeBytes))
                    if (phase == UpdatePhase.DOWNLOADING || !ready && prompt.received > 0) {
                        LinearProgressIndicator(
                            progress = { (prompt.received.toDouble() / release.sizeBytes).toFloat() },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                if (status != null) Text(status)
                if (prompt.message != null) Text(prompt.message,
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Terracotta)
                if (phase == UpdatePhase.OFFER && !ready && prompt.received > 0) {
                    TextButton(onClick = updates::cancelDownload) { Text("取消下载") }
                }
                if (release != null && release.notes.isNotBlank()) Text(release.notes)
            }
        },
        confirmButton = { confirm?.let { (label, click) -> PrimaryButton(onClick = click) { Text(label) } } },
        dismissButton = { dismiss?.let { (label, click) -> TextButton(onClick = click) { Text(label) } } },
    )
}

@Suppress("DEPRECATION")
private fun openInstaller(context: Context, apk: File): Boolean = try {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.ota", apk)
    val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    val installer = context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY)
    if (installer == null) false
    else {
        context.startActivity(intent.setClassName(installer.activityInfo.packageName, installer.activityInfo.name))
        true
    }
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
} catch (_: IllegalArgumentException) {
    false
}
