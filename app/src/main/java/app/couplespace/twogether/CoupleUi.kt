package app.couplespace.twogether

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneOffset

internal val Linen: Color @Composable get() = MaterialTheme.colorScheme.background
internal val Paper: Color @Composable get() = MaterialTheme.colorScheme.surface
internal val Ink: Color @Composable get() = MaterialTheme.colorScheme.onSurface
internal val Muted: Color @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
internal val Rose: Color @Composable get() = MaterialTheme.colorScheme.primary
internal val Blush: Color @Composable get() = MaterialTheme.colorScheme.primaryContainer
internal val SelectedInk: Color @Composable get() = MaterialTheme.colorScheme.onPrimaryContainer
internal val Terracotta: Color @Composable get() = MaterialTheme.colorScheme.error
internal val Outline: Color @Composable get() = MaterialTheme.colorScheme.outline
internal val Line: Color @Composable get() = MaterialTheme.colorScheme.outlineVariant
internal val Disabled: Color @Composable get() = MaterialTheme.colorScheme.surfaceVariant
internal val PhotoCanvas = Color(0xFF2C2029)
internal val PhotoInk = Color(0xFFFFF8FA)

internal val PageMargin = 17.dp
internal val Panel = RoundedCornerShape(22.dp)
internal val ControlShape = RoundedCornerShape(15.dp)
internal val SheetShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
internal val LocalTopClearance = compositionLocalOf { 0.dp }
internal val LocalBottomClearance = compositionLocalOf { 0.dp }
internal val LocalSheetTitleClearance = compositionLocalOf { 64.dp }
internal val contentInsets: PaddingValues
    @Composable get() = PaddingValues(start = PageMargin, top = LocalTopClearance.current, end = PageMargin,
        bottom = LocalBottomClearance.current + 16.dp)
internal val systemInsets: WindowInsets
    @Composable get() = WindowInsets.systemBars.union(WindowInsets.displayCutout)

@Composable
internal fun ToolCard(modifier: Modifier = Modifier, color: Color = Paper, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = Panel, color = color, contentColor = Ink, border = BorderStroke(1.dp, Line)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
internal fun ToolIcon(icon: ImageVector) {
    Box(Modifier.size(40.dp).background(Blush, ControlShape), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(22.dp), tint = SelectedInk)
    }
}

@Composable
internal fun DetailButton(label: String, value: String, icon: ImageVector? = null, enabled: Boolean = true, open: () -> Unit) {
    SecondaryButton(onClick = open, modifier = Modifier.fillMaxWidth(), enabled = enabled) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(20.dp), tint = Muted)
            Spacer(Modifier.width(8.dp))
        }
        Text(label, Modifier.weight(1f))
        Text(value, Modifier.padding(horizontal = 8.dp), color = Muted, textAlign = TextAlign.End)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp), tint = Muted)
    }
}

internal fun LocalDate.monthDayLabel() = "${monthValue}月${dayOfMonth}日"

@Composable
internal fun CoupleTheme(content: @Composable () -> Unit) = GardenAppearance { colors ->
    val body = type(16, 24)
    val label = type(14, 20, FontWeight.Medium)
    val small = type(12, 16)
    val typography = Typography(
        displayLarge = type(44, 52, FontWeight.SemiBold).copy(fontFeatureSettings = "tnum"),
        headlineSmall = type(24, 32, FontWeight.Bold), titleLarge = type(20, 28, FontWeight.SemiBold),
        titleMedium = type(17, 24, FontWeight.SemiBold), titleSmall = label, bodyLarge = body, bodyMedium = body, bodySmall = small,
        labelLarge = label, labelMedium = small, labelSmall = small,
    )
    CompositionLocalProvider(LocalPhotoAnchors provides remember { PhotoAnchors() }) {
        MaterialTheme(colors, typography = typography, shapes = Shapes(extraSmall = ControlShape, small = ControlShape, large = Panel), content = content)
    }
}

private fun type(size: Int, height: Int, weight: FontWeight = FontWeight.Normal) = TextStyle(
    fontFamily = FontFamily.SansSerif, fontSize = size.sp, lineHeight = height.sp, fontWeight = weight,
)

@Composable
internal fun PrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    working: Boolean = false,
    destructive: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed) .975f else 1f, tween(110), label = "Button press")
    Button(onClick = onClick, interactionSource = interactions,
        modifier = modifier.heightIn(min = 48.dp).graphicsLayer { scaleX = scale.value; scaleY = scale.value },
        enabled = enabled && !working,
        shape = CircleShape, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp), colors = ButtonDefaults.buttonColors(
            containerColor = if (destructive) Terracotta else Rose,
            disabledContainerColor = Disabled, disabledContentColor = Muted,
        )) {
        if (working) {
            CircularProgressIndicator(Modifier.size(16.dp), color = Muted, strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
        }
        content()
    }
}

@Composable
internal fun SecondaryButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
                             destructive: Boolean = false, content: @Composable RowScope.() -> Unit) {
    val foreground = if (destructive) Terracotta else Ink
    OutlinedButton(onClick = onClick, modifier = modifier.heightIn(min = 48.dp), enabled = enabled, shape = CircleShape,
        border = BorderStroke(1.dp, if (destructive) Terracotta else Outline),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = foreground, disabledContentColor = Muted),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp), content = content)
}

@Composable
internal fun PersonMark(own: Boolean, modifier: Modifier = Modifier) {
    GardenAvatar(own, modifier.size(36.dp))
}

@Composable
internal fun fieldColors(borderless: Boolean = false) = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = Paper, unfocusedContainerColor = Paper, errorContainerColor = Paper,
    disabledContainerColor = Disabled, disabledTextColor = Muted, disabledLabelColor = Muted,
    focusedBorderColor = if (borderless) Color.Transparent else Rose,
    unfocusedBorderColor = if (borderless) Color.Transparent else Outline,
    disabledBorderColor = if (borderless) Color.Transparent else Line,
)

@Composable
internal fun Header(title: String, back: (() -> Unit)? = null, centered: Boolean = false,
                     subtitle: String? = null, backDescription: String = "返回", action: @Composable () -> Unit = {}) {
    if (centered) {
        CenteredToolbar(title, start = {
            if (back != null) IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, backDescription) }
        }, end = action)
    } else {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = if (back == null) PageMargin else 8.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (back != null) IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, backDescription) }
            Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                if (subtitle != null) Text(subtitle, color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            action()
        }
    }
}

@Composable
private fun CenteredToolbar(title: String, start: @Composable () -> Unit, end: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { start() }
        Text(title, Modifier.weight(1.5f).semantics { heading() }.padding(horizontal = 4.dp),
            style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { end() }
    }
}

@Composable
internal fun <T> Segments(options: List<T>, selection: T, onSelect: (T) -> Unit,
                          enabled: Boolean = true, label: (T) -> String) {
    Row(Modifier.fillMaxWidth().clip(Panel).background(Blush).selectableGroup().padding(4.dp)
        .selectionTrack(options.indexOf(selection), options.size, Paper),
        verticalAlignment = Alignment.CenterVertically) {
        for (item in options) {
            val selected = item == selection
            Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(Panel)
                .selectable(selected, enabled = enabled, role = Role.Tab, onClick = { onSelect(item) }).padding(4.dp),
                contentAlignment = Alignment.Center) {
                Text(label(item), color = if (selected) SelectedInk else Muted,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
internal fun <T> UnderlineTabs(options: List<T>, selection: T, onSelect: (T) -> Unit,
                               modifier: Modifier = Modifier, label: (T) -> String) {
    Box(modifier.fillMaxWidth()) { Segments(options, selection, onSelect, label = label) }
}

@Composable
internal fun Modifier.glassSurface(
    backdrop: LayerBackdrop?, shape: Shape = CircleShape, tint: Color = Paper, large: Boolean = false,
): Modifier {
    // The tint keeps the foreground readable even over a black or white photo.
    val dark = tint == PhotoCanvas || LocalNight.current
    val fill = tint.copy(alpha = if (dark) 0.72f else 0.64f)
    val fallback = tint.copy(alpha = if (dark) 0.84f else 0.90f)
    val edge = if (dark) PhotoInk.copy(alpha = 0.34f) else Color.White.copy(alpha = 0.92f)
    val lowerEdge = if (dark) PhotoInk.copy(alpha = 0.16f) else Line
    val elevation = if (large) shadow(7.dp, shape, clip = false, ambientColor = Muted, spotColor = Muted) else this
    return (if (backdrop != null) elevation.drawBackdrop(backdrop = backdrop, shape = { shape }, effects = {
        blur((if (large) 16.dp else 9.dp).toPx())
        lens((if (large) 20.dp else 8.dp).toPx(), (if (large) 21.dp else 12.dp).toPx())
    }, highlight = { Highlight.Plain }, shadow = null, onDrawSurface = { drawRect(fill) })
    else elevation.background(fallback, shape)).border(1.dp, Brush.verticalGradient(listOf(edge, lowerEdge)), shape)
}

@Composable
internal fun FullPage(close: () -> Unit, darkCanvas: Boolean = false, transparent: Boolean = false, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        val window = (view.parent as? DialogWindowProvider)?.window
        val light = !darkCanvas && !LocalNight.current
        SideEffect {
            if (window != null) {
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = light
                    isAppearanceLightNavigationBars = light
                }
                if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
            }
        }
        Surface(Modifier.fillMaxSize(), color = if (transparent) Color.Transparent else if (darkCanvas) PhotoCanvas else Linen, content = content)
    }
}

@Composable
internal fun EditorSheet(title: String, working: Boolean, canSave: Boolean, close: () -> Unit,
                         saveLabel: String = "保存", save: () -> Unit, closeLabel: String = "取消",
                         error: String? = null, onSaved: (() -> Unit)? = null,
                         content: @Composable ColumnScope.() -> Unit) {
    ActionSheet(close, dismissEnabled = !working, onSaved = onSaved) {
        val dismiss = LocalSheetDismiss.current
        val focus = androidx.compose.ui.platform.LocalFocusManager.current
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = PageMargin).padding(bottom = 12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                if (closeLabel == "关闭") {
                    IconButton(onClick = dismiss, enabled = !working) { Icon(Icons.Filled.Close, closeLabel) }
                } else TextButton(onClick = dismiss, enabled = !working) { Text(closeLabel) }
            }
            Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
            HorizontalDivider(color = Line)
            if (error != null) {
                Text(error, Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = Terracotta)
            }
            PrimaryButton(modifier = Modifier.fillMaxWidth().padding(top = 8.dp), working = working,
                enabled = canSave, onClick = { focus.clearFocus(); save() }) { Text(saveLabel) }
        }
    }
}

@Composable
internal fun PanelSheet(title: String, close: () -> Unit, dismissEnabled: Boolean = true,
                        action: @Composable () -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    ActionSheet(close, dismissEnabled = dismissEnabled) {
        Column(Modifier.fillMaxWidth()) {
            Header(title, back = LocalSheetDismiss.current.takeIf { dismissEnabled }, action = action)
            content()
        }
    }
}

internal val LocalSheetDismiss = staticCompositionLocalOf<() -> Unit> { error("Missing sheet") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ActionSheet(onDismiss: () -> Unit, dismissEnabled: Boolean = true, darkBackdrop: Boolean = false,
                         sheetGesturesEnabled: Boolean = true, onSaved: (() -> Unit)? = null,
                         content: @Composable ColumnScope.() -> Unit) {
    val canDismiss by rememberUpdatedState(dismissEnabled && onSaved == null)
    val saved by rememberUpdatedState(onSaved)
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = {
        it != SheetValue.Hidden || canDismiss || saved != null
    })
    LaunchedEffect(onSaved != null) {
        if (saved != null) {
            state.hide()
            saved?.invoke()
        }
    }
    val scope = rememberCoroutineScope()
    val dismissAction by rememberUpdatedState(onDismiss)
    val dismiss: () -> Unit = remember(state) {
        {
            if (canDismiss && state.isVisible) scope.launch {
                state.hide()
                if (!state.isVisible && canDismiss) dismissAction()
            }
            Unit
        }
    }
    val titleClearance = LocalSheetTitleClearance.current
    val topInsets = WindowInsets.statusBars.union(WindowInsets.displayCutout)
    ModalBottomSheet(onDismissRequest = { if (canDismiss) onDismiss() }, sheetState = state,
        sheetGesturesEnabled = sheetGesturesEnabled && onSaved == null,
        shape = SheetShape, containerColor = Paper, tonalElevation = 0.dp, scrimColor = PhotoCanvas.copy(alpha = 0.38f),
        dragHandle = { BottomSheetDefaults.DragHandle(color = Outline.copy(alpha = 0.55f), width = 40.dp) },
        properties = ModalBottomSheetProperties(isAppearanceLightStatusBars = !darkBackdrop && !LocalNight.current,
            isAppearanceLightNavigationBars = !LocalNight.current, shouldDismissOnBackPress = dismissEnabled),
    ) {
        // Measure the body after the drag handle while keeping the sheet's bottom anchor at the window edge.
        Column(Modifier.fillMaxWidth().layout { measurable, constraints ->
            val top = topInsets.getTop(this) + titleClearance.roundToPx()
            val available = (constraints.maxHeight - top).coerceAtLeast(constraints.minHeight)
            val body = measurable.measure(constraints.copy(maxHeight = available))
            layout(body.width, body.height) { body.placeRelative(0, 0) }
        }) {
            CompositionLocalProvider(LocalSheetDismiss provides dismiss) { content() }
        }
    }
}

@Composable
internal fun ConfirmDialog(title: String, label: String = "删除", onDismiss: () -> Unit,
                           working: Boolean = false, error: String? = null, darkBackdrop: Boolean = false,
                           destructive: Boolean = true, confirm: () -> Unit) {
    ActionSheet(onDismiss, dismissEnabled = !working, darkBackdrop = darkBackdrop) {
        Column(Modifier.fillMaxWidth().padding(start = PageMargin, end = PageMargin, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(title, Modifier.fillMaxWidth().semantics { heading() }, style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center)
            error?.let { Text(it, Modifier.fillMaxWidth(), color = Terracotta, textAlign = TextAlign.Center) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SecondaryButton(onClick = LocalSheetDismiss.current, Modifier.weight(1f), enabled = !working) { Text("取消") }
                PrimaryButton(onClick = confirm, Modifier.weight(1f), working = working, destructive = destructive) { Text(label) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DateSheet(title: String, initial: LocalDate, max: LocalDate? = null, onDismiss: () -> Unit,
                       working: Boolean = false, error: String? = null, preselect: Boolean = true,
                       min: LocalDate? = null, save: (LocalDate) -> Unit) {
    val options = remember(min, max) {
        object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) =
                (min == null || utcTimeMillis >= min.utcMillis()) && (max == null || utcTimeMillis <= max.utcMillis())
            override fun isSelectableYear(year: Int) = (min == null || year >= min.year) && (max == null || year <= max.year)
        }
    }
    ActionSheet(onDismiss, dismissEnabled = !working) {
        BoxWithConstraints(Modifier.widthIn(max = 440.dp).fillMaxWidth().align(Alignment.CenterHorizontally)) {
            val calendarFits = maxWidth >= 360.dp
            val state = rememberDatePickerState(initialSelectedDateMillis = if (preselect) initial.utcMillis() else null,
                initialDisplayedMonthMillis = initial.utcMillis(),
                initialDisplayMode = if (calendarFits) DisplayMode.Picker else DisplayMode.Input,
                yearRange = minOf(1900, initial.year)..maxOf(2100, initial.year), selectableDates = options)
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = PageMargin), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    if (calendarFits) {
                        val calendar = state.displayMode == DisplayMode.Picker
                        TextButton(enabled = !working, onClick = { state.displayMode = if (calendar) DisplayMode.Input else DisplayMode.Picker }) {
                            Text(if (calendar) "输入日期" else "选择日期")
                        }
                    }
                }
                DatePicker(state, title = null, headline = null, showModeToggle = false,
                    modifier = Modifier.fillMaxWidth())
                if (error != null) Text(error, Modifier.padding(horizontal = PageMargin).padding(bottom = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }, color = Terracotta)
                Row(Modifier.fillMaxWidth().padding(horizontal = PageMargin),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SecondaryButton(onClick = LocalSheetDismiss.current, Modifier.weight(1f), enabled = !working) { Text("取消") }
                    PrimaryButton(modifier = Modifier.weight(1f), enabled = state.selectedDateMillis != null, working = working, onClick = {
                        state.selectedDateMillis?.let { save(LocalDate.ofEpochDay(Math.floorDiv(it, 86_400_000L))) }
                    }) { Text("保存") }
                }
            }
        }
    }
}

private fun LocalDate.utcMillis() = atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()

@Composable
internal fun Toggle(label: String, checked: Boolean, enabled: Boolean = true, icon: ImageVector? = null, changed: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = changed),
        verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Icon(icon, null, tint = if (enabled) Ink else Muted)
            Spacer(Modifier.width(12.dp))
        }
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

internal suspend fun attempt(message: String, action: suspend () -> Unit): String? = try {
    action()
    null
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: ServerError) {
    if (error.status == 401) "登录已失效，请重新登录" else message
} catch (_: OversizeRecordPhoto) {
    "照片超过 64 MiB，请选择较小的照片"
} catch (_: IOException) {
    "操作未完成，请检查连接或文件后重试"
} catch (_: IllegalStateException) {
    message
}
