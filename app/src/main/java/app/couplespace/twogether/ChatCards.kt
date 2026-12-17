package app.couplespace.twogether

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

internal val MessageWidth = 292.dp

@Composable
internal fun ChatCard(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    status: String? = null,
    statusAlert: Boolean = false,
    muted: Boolean = false,
    body: (@Composable ColumnScope.() -> Unit)? = null,
    actions: (@Composable () -> Unit)? = null,
) {
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(start = 14.dp, end = 12.dp, top = 14.dp, bottom = if (body == null && actions == null) 7.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier.size(36.dp).background(Paper.copy(alpha = .74f), ControlShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, null, Modifier.size(20.dp), tint = if (muted) Muted else SelectedInk)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (muted) Muted else Ink,
                )
                if (subtitle != null) {
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Muted)
                }
            }
            if (status != null) ChatCardStatus(status, statusAlert)
        }
        if (body != null) {
            Column(
                Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = body,
            )
        }
        if (actions != null) {
            HorizontalDivider(color = Line)
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) { actions() }
        }
    }
}

@Composable
private fun ChatCardStatus(text: String, alert: Boolean) {
    Text(
        text,
        Modifier
            .widthIn(max = 96.dp)
            .then(if (alert) Modifier.background(Blush, CircleShape) else Modifier.border(1.dp, Line, CircleShape))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        color = if (alert) SelectedInk else Muted,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Medium,
        textAlign = TextAlign.Center,
    )
}

@Composable
internal fun ChatCardRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
        Text(label, color = Muted, style = MaterialTheme.typography.bodyMedium)
        Text(value, Modifier.padding(start = 12.dp), color = Ink, style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.End)
    }
}

@Composable
internal fun ChatCardChip(icon: ImageVector, label: String, value: String) {
    Row(
        Modifier.border(1.dp, Line, CircleShape).padding(start = 8.dp, end = 12.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(icon, null, Modifier.size(15.dp), tint = Rose)
        Text(label, color = Muted, style = MaterialTheme.typography.labelLarge)
        Text(value, color = Ink, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun ChatCardAction(
    text: String,
    primary: Boolean = false,
    enabled: Boolean = true,
    working: Boolean = false,
    onClick: () -> Unit,
) {
    if (primary) {
        PrimaryButton(onClick = onClick, enabled = enabled, working = working) {
            Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        }
    } else {
        SecondaryButton(onClick = onClick, enabled = enabled && !working) {
            if (working) {
                CircularProgressIndicator(Modifier.size(16.dp), color = Muted, strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
    }
}
