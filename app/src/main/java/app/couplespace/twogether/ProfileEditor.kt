package app.couplespace.twogether

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.CachePolicy
import coil.size.Scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

internal data class Portrait(val name: String, val bear: Boolean, val photo: File?)
internal data class Portraits(val me: Portrait, val partner: Portrait)
internal val LocalPortraits = compositionLocalOf {
    Portraits(Portrait("我", true, null), Portrait("伴侣", false, null))
}

@Composable
internal fun portraits(repo: CoupleRepository, data: ScreenData): Portraits {
    val session = data.session
    val people = data.items("portraits")
    @Composable fun person(own: Boolean): Portrait {
        val row = people.firstOrNull { (it.id == session?.id) == own }
        val name = row?.optString("name") ?: if (own) session?.member?.optString("displayName") else null
        val bear = row?.optBoolean("bear") ?: (own == (session?.gender == Gender.MALE))
        return Portrait(name.orEmpty().ifBlank { if (own) "我" else "伴侣" }, bear,
            row?.let { mediaAt(repo, data, "portraits", it, "avatar") })
    }
    return Portraits(person(true), person(false))
}

private suspend fun avatarBytes(context: Context, uri: Uri) = withContext(Dispatchers.IO) {
    val request = ImageRequest.Builder(context).data(uri).size(512, 512).scale(Scale.FIT)
        .memoryCachePolicy(CachePolicy.DISABLED).diskCachePolicy(CachePolicy.DISABLED).allowHardware(false).build()
    val source = (context.imageLoader.execute(request).drawable as? BitmapDrawable)?.bitmap ?: throw IOException()
    val side = minOf(source.width, source.height)
    val square = Bitmap.createBitmap(source, (source.width - side) / 2, (source.height - side) / 2, side, side)
    ByteArrayOutputStream().use {
        if (!square.compress(Bitmap.CompressFormat.JPEG, 90, it)) throw IOException()
        it.toByteArray()
    }
}

@Composable
internal fun ProfileEditor(repo: CoupleRepository, session: Session, close: () -> Unit) {
    val initial = session.member.optString("username")
    var name by rememberSaveable { mutableStateOf(initial) }
    var photo by rememberSaveable { mutableStateOf<Uri?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) {
        if (it != null) { photo = it; error = null }
    }
    val choose = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    val valid = validUsername(name) || (initial.isEmpty() && name.isEmpty())
    EditorSheet("编辑资料", busy, valid && (name.trim().lowercase() != initial || photo != null), close, error = error, save = {
        busy = true
        scope.launch {
            try {
                repo.updateProfile(session.id, name, photo?.let { avatarBytes(context, it) })
                close()
            } catch (e: ServerError) {
                error = if (e.status == 409) "用户名已被使用" else "资料未保存，请重试"
            } catch (_: IOException) {
                error = "无法保存，请检查图片或网络"
            } catch (_: SecurityException) {
                error = "请重新选择头像"
            } finally { busy = false }
        }
    }) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            val avatar = Modifier.size(88.dp).clip(CircleShape).clickable(enabled = !busy, onClick = choose)
            if (photo == null) GardenAvatar(true, avatar)
            else AsyncImage(photo, "新头像", avatar, contentScale = ContentScale.Crop)
            TextButton(enabled = !busy, onClick = choose) { Text("更换头像") }
        }
        OutlinedTextField(name, { name = it; error = null }, Modifier.fillMaxWidth(), singleLine = true,
            enabled = !busy, label = { Text("登录用户名") }, isError = !valid,
            supportingText = if (valid) null else ({ Text(usernameHint) }))
    }
}
