package app.couplespace.twogether

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import org.json.JSONObject

internal val PeriodTint: Color @Composable get() =
    lerp(Color(0xFFFCE0D5), Color(0xFF593E56), LocalDusk.current)

@Composable
internal fun CareGardenHeader(visible: Boolean, today: LocalDate, partner: JSONObject?, header: @Composable () -> Unit) {
    val date = partner?.periodDate("next")
    val forecast = when {
        date == null -> null
        date < today -> "预计日期已过 · ${date.monthDayLabel()}"
        else -> "下次预计 ${date.monthDayLabel()}"
    }
    val title = when {
        partner == null -> null
        partner.optBoolean("active") -> "伴侣经期中"
        partner.optBoolean("endedToday") -> "伴侣经期已结束"
        else -> "伴侣当前未在经期"
    }
    Box(Modifier.fillMaxWidth()) {
        GardenScene(Modifier.matchParentSize(), visible, period = PeriodMode.CARE)
        Column(Modifier.fillMaxWidth().windowInsetsPadding(systemInsets.only(WindowInsetsSides.Horizontal)),
            horizontalAlignment = Alignment.CenterHorizontally) {
            header()
            Column(Modifier.padding(horizontal = PageMargin).heightIn(min = 68.dp),
                verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                if (title != null) Text(title, fontWeight = FontWeight.SemiBold, fontSize = 23.sp, lineHeight = 36.sp)
                forecast?.let { Text(it, color = Ink, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center) }
            }
            Spacer(Modifier.height(134.dp))
            Box(Modifier.fillMaxWidth().height(23.dp).background(Linen, SheetShape))
        }
    }
}

@Composable
internal fun GardenButton(label: String, icon: ImageVector, modifier: Modifier, enabled: Boolean, primary: Boolean = false, click: () -> Unit) {
    val content: @Composable RowScope.() -> Unit = {
        Icon(icon, null, Modifier.size(19.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, textAlign = TextAlign.Center)
    }
    if (primary) PrimaryButton(click, modifier, enabled, content = content)
    else FilledTonalButton(click, modifier.heightIn(min = 48.dp), enabled = enabled, contentPadding = PaddingValues(horizontal = 8.dp),
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = Blush, contentColor = SelectedInk), content = content)
}

@Composable
internal fun PeriodDayCard(day: LocalDate, today: LocalDate, current: CycleEntry?,
                           note: JSONObject?, busy: Boolean, edit: (String) -> Unit, share: (() -> Unit)?) {
    if (day > today) return
    Surface(Modifier.fillMaxWidth(), shape = Panel, color = Paper, shadowElevation = 1.dp) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (day == today) "每日速记" else "${day.monthDayLabel()}的速记", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth()) {
                for (field in periodQuickFields(current != null, note?.optString("flow").orEmpty())) {
                    val value = note?.optString(field).orEmpty()
                    Column(Modifier.weight(1f).clip(ControlShape).clickable(enabled = !busy, role = Role.Button) { edit(field) },
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        PeriodGlyph(field, value)
                        Text(periodDayFieldLabel(field, current != null), color = Muted, style = MaterialTheme.typography.bodySmall)
                        Text(value.ifBlank { "未记录" }, fontWeight = FontWeight.SemiBold, fontSize = 15.sp,
                            maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GardenButton(if (note != null) "编辑速记" else "添加速记",
                    Icons.Filled.Edit, Modifier.weight(1.35f), !busy, true) { edit("") }
                if (share != null) GardenButton("分享记录", ShareIcon, Modifier.weight(1f), !busy, click = share)
            }
        }
    }
}
