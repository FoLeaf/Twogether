package app.couplespace.twogether

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

internal val CoupleIcon = outlineIcon("Couple") {
    moveTo(15f, 20f); verticalLineTo(18f); curveTo(15f, 15.8f, 13.2f, 14f, 11f, 14f)
    horizontalLineTo(7f); curveTo(4.8f, 14f, 3f, 15.8f, 3f, 18f); verticalLineTo(20f)
    moveTo(12.5f, 7.5f); arcTo(3.5f, 3.5f, 0f, true, true, 5.5f, 7.5f)
    arcTo(3.5f, 3.5f, 0f, true, true, 12.5f, 7.5f)
    moveTo(21f, 20f); verticalLineTo(18f); curveTo(21f, 16.1f, 19.7f, 14.5f, 18f, 14.1f)
    moveTo(16f, 4.2f); curveTo(19.5f, 5.1f, 19.5f, 9.9f, 16f, 10.8f)
}

internal val FilledCoupleIcon = filledIcon("FilledCouple") {
    moveTo(12.5f, 7.5f); arcTo(3.5f, 3.5f, 0f, true, true, 5.5f, 7.5f)
    arcTo(3.5f, 3.5f, 0f, true, true, 12.5f, 7.5f); close()
    moveTo(9f, 13f); curveTo(5.4f, 13f, 2.5f, 15.3f, 2.5f, 18.5f)
    verticalLineTo(20f); horizontalLineTo(15.5f); verticalLineTo(18.5f)
    curveTo(15.5f, 15.3f, 12.6f, 13f, 9f, 13f); close()
    moveTo(19.5f, 7.5f); arcTo(3.2f, 3.2f, 0f, true, true, 13.1f, 7.5f)
    arcTo(3.2f, 3.2f, 0f, true, true, 19.5f, 7.5f); close()
    moveTo(16.3f, 13f); curveTo(19.4f, 13f, 21.5f, 15.3f, 21.5f, 18.5f)
    verticalLineTo(20f); horizontalLineTo(16.8f); verticalLineTo(18.5f)
    curveTo(16.8f, 16.3f, 15.9f, 14.5f, 14.4f, 13.3f)
    quadTo(15.3f, 13f, 16.3f, 13f); close()
}

internal val ChatIcon = outlineIcon("Chat", PathBuilder::chatBubble)
internal val FilledChatIcon = filledIcon("FilledChat", PathBuilder::chatBubble)

private fun PathBuilder.chatBubble() {
    moveTo(21f, 11.5f); curveTo(21f, 16.2f, 16.9f, 19f, 12f, 19f)
    curveTo(10.8f, 19f, 9.7f, 18.8f, 8.6f, 18.5f); lineTo(3f, 21f); lineTo(4.4f, 15.9f)
    curveTo(3.5f, 14.7f, 3f, 13.2f, 3f, 11.5f); curveTo(3f, 7f, 7f, 4f, 12f, 4f)
    curveTo(17f, 4f, 21f, 7f, 21f, 11.5f); close()
}

internal val CalendarIcon = outlineIcon("Calendar") {
    moveTo(5f, 5f); horizontalLineTo(19f); quadTo(21f, 5f, 21f, 7f)
    verticalLineTo(19f); quadTo(21f, 21f, 19f, 21f); horizontalLineTo(5f)
    quadTo(3f, 21f, 3f, 19f); verticalLineTo(7f); quadTo(3f, 5f, 5f, 5f); close()
    moveTo(3f, 10f); horizontalLineTo(21f)
    moveTo(8f, 3f); verticalLineTo(7f)
    moveTo(16f, 3f); verticalLineTo(7f)
}

internal val FilledCalendarIcon = filledIcon("FilledCalendar") {
    moveTo(5f, 5f); horizontalLineTo(7f); verticalLineTo(3f); horizontalLineTo(9f)
    verticalLineTo(5f); horizontalLineTo(15f); verticalLineTo(3f); horizontalLineTo(17f)
    verticalLineTo(5f); horizontalLineTo(19f); quadTo(21f, 5f, 21f, 7f)
    verticalLineTo(19f); quadTo(21f, 21f, 19f, 21f); horizontalLineTo(5f)
    quadTo(3f, 21f, 3f, 19f); verticalLineTo(7f); quadTo(3f, 5f, 5f, 5f); close()
    moveTo(5f, 7f); horizontalLineTo(19f); verticalLineTo(10f)
    horizontalLineTo(5f); close()
}

internal val RingsIcon = outlineIcon("Rings") {
    moveTo(15f, 11f); arcTo(6.5f, 6.5f, 0f, true, true, 2f, 11f)
    arcTo(6.5f, 6.5f, 0f, true, true, 15f, 11f)
    moveTo(22f, 13f); arcTo(6.5f, 6.5f, 0f, true, true, 9f, 13f)
    arcTo(6.5f, 6.5f, 0f, true, true, 22f, 13f)
}

internal val BirthdayIcon = outlineIcon("Birthday") {
    moveTo(3f, 14f); quadTo(3f, 12f, 5f, 12f); horizontalLineTo(19f); quadTo(21f, 12f, 21f, 14f)
    verticalLineTo(21f); horizontalLineTo(3f); close()
    moveTo(3f, 16f); quadTo(6f, 18.5f, 9f, 16f); quadTo(12f, 18.5f, 15f, 16f); quadTo(18f, 18.5f, 21f, 16f)
    moveTo(7f, 12f); verticalLineTo(8f); moveTo(12f, 12f); verticalLineTo(8f); moveTo(17f, 12f); verticalLineTo(8f)
    moveTo(7f, 5f); verticalLineTo(4f); moveTo(12f, 5f); verticalLineTo(3f); moveTo(17f, 5f); verticalLineTo(4f)
}

internal val BellIcon = outlineIcon("Bell") {
    moveTo(10f, 21f); quadTo(12f, 23f, 14f, 21f)
    moveTo(3f, 18f); quadTo(6f, 15f, 6f, 10f); curveTo(6f, 3f, 18f, 3f, 18f, 10f)
    quadTo(18f, 15f, 21f, 18f); close()
    moveTo(12f, 5f); verticalLineTo(3f)
}

internal val PeriodIcon = outlineIcon("Period") {
    moveTo(12f, 3f); curveTo(9f, 7.5f, 5f, 11f, 5f, 15f)
    curveTo(5f, 23f, 19f, 23f, 19f, 15f); curveTo(19f, 11f, 15f, 7.5f, 12f, 3f); close()
}

internal val PeriodPainIcon = outlineIcon("PeriodPain") {
    moveTo(13f, 2.5f)
    lineTo(4.5f, 13.5f)
    lineTo(10.5f, 13.5f)
    lineTo(9.5f, 21.5f)
    lineTo(19.5f, 10.5f)
    lineTo(13.5f, 10.5f)
    close()
}

internal val PhoneIcon = outlineIcon("Phone") {
    moveTo(7f, 3f); horizontalLineTo(17f); quadTo(19f, 3f, 19f, 5f)
    verticalLineTo(19f); quadTo(19f, 21f, 17f, 21f); horizontalLineTo(7f)
    quadTo(5f, 21f, 5f, 19f); verticalLineTo(5f); quadTo(5f, 3f, 7f, 3f); close()
    moveTo(10f, 6f); horizontalLineTo(14f)
}

internal val ShareIcon = outlineIcon("Share") {
    moveTo(21f, 3f); lineTo(14f, 21f); lineTo(10f, 14f); lineTo(3f, 10f); close()
    moveTo(10f, 14f); lineTo(21f, 3f)
}

internal val DownloadIcon = outlineIcon("Download") {
    moveTo(12f, 3f); verticalLineTo(15f); moveTo(7f, 10f); lineTo(12f, 15f); lineTo(17f, 10f)
    moveTo(4f, 17f); verticalLineTo(19f); quadTo(4f, 21f, 6f, 21f); horizontalLineTo(18f)
    quadTo(20f, 21f, 20f, 19f); verticalLineTo(17f)
}

internal val PictureIcon = outlineIcon("Picture") {
    moveTo(5f, 4f); horizontalLineTo(19f); quadTo(21f, 4f, 21f, 6f)
    verticalLineTo(18f); quadTo(21f, 20f, 19f, 20f); horizontalLineTo(5f)
    quadTo(3f, 20f, 3f, 18f); verticalLineTo(6f); quadTo(3f, 4f, 5f, 4f); close()
    moveTo(3f, 16.5f); lineTo(8f, 12f); lineTo(12f, 15.5f); lineTo(15f, 12.5f); lineTo(21f, 18f)
    moveTo(16.5f, 8.5f); horizontalLineTo(16.6f)
}

internal val MicrophoneIcon = outlineIcon("Microphone") {
    moveTo(12f, 3f); curveTo(10.3f, 3f, 9f, 4.3f, 9f, 6f); verticalLineTo(11f)
    curveTo(9f, 15f, 15f, 15f, 15f, 11f); verticalLineTo(6f); curveTo(15f, 4.3f, 13.7f, 3f, 12f, 3f); close()
    moveTo(6f, 10f); verticalLineTo(11f); curveTo(6f, 19f, 18f, 19f, 18f, 11f); verticalLineTo(10f)
    moveTo(12f, 17f); verticalLineTo(21f)
    moveTo(9f, 21f); horizontalLineTo(15f)
}

internal val AttachmentIcon = outlineIcon("Attachment") {
    moveTo(8f, 15f); lineTo(15f, 8f); curveTo(17f, 6f, 20f, 9f, 18f, 11f)
    lineTo(10f, 19f); curveTo(6f, 23f, 1f, 18f, 5f, 14f); lineTo(14f, 5f)
    curveTo(19f, 0f, 25f, 6f, 20f, 11f); lineTo(12f, 19f)
}

internal val CopyIcon = outlineIcon("Copy") {
    moveTo(8f, 16f); horizontalLineTo(5f); quadTo(3f, 16f, 3f, 14f)
    verticalLineTo(5f); quadTo(3f, 3f, 5f, 3f); horizontalLineTo(14f)
    quadTo(16f, 3f, 16f, 5f); verticalLineTo(8f)
    moveTo(10f, 8f); horizontalLineTo(19f); quadTo(21f, 8f, 21f, 10f)
    verticalLineTo(19f); quadTo(21f, 21f, 19f, 21f); horizontalLineTo(10f)
    quadTo(8f, 21f, 8f, 19f); verticalLineTo(10f); quadTo(8f, 8f, 10f, 8f); close()
}

internal val ReplyIcon = outlineIcon("Reply") {
    moveTo(9f, 5f); lineTo(3f, 11f); lineTo(9f, 17f)
    moveTo(3f, 11f); horizontalLineTo(15f); quadTo(21f, 11f, 21f, 18f)
}

internal val ClockIcon = outlineIcon("Clock") {
    moveTo(21f, 12f); arcTo(9f, 9f, 0f, true, true, 3f, 12f)
    arcTo(9f, 9f, 0f, true, true, 21f, 12f)
    moveTo(12f, 7f); verticalLineTo(12f); lineTo(15f, 14f)
}

internal val ReadIcon = outlineIcon("Read") {
    moveTo(2f, 13f); lineTo(6f, 17f); lineTo(15f, 8f)
    moveTo(11f, 16f); lineTo(12f, 17f); lineTo(21f, 8f)
}

internal val ShowPasswordIcon = outlineIcon("ShowPassword") { eye() }

internal val FileIcon = outlineIcon("File") {
    moveTo(6f, 3f); horizontalLineTo(14f); lineTo(19f, 8f); verticalLineTo(20f)
    quadTo(19f, 21f, 18f, 21f); horizontalLineTo(6f); quadTo(5f, 21f, 5f, 20f)
    verticalLineTo(4f); quadTo(5f, 3f, 6f, 3f); close()
    moveTo(14f, 3f); verticalLineTo(8f); horizontalLineTo(19f)
    moveTo(9f, 12f); horizontalLineTo(15f)
    moveTo(9f, 16f); horizontalLineTo(15f)
}

internal val HidePasswordIcon = outlineIcon("HidePassword") {
    moveTo(3f, 3f); lineTo(21f, 21f)
    moveTo(1.5f, 12f); curveTo(2.6f, 10.3f, 4f, 8.8f, 5.1f, 7.8f)
    moveTo(7.5f, 6.2f); curveTo(12f, 3.3f, 18f, 5.5f, 22.5f, 12f)
    curveTo(21.6f, 13.3f, 20.4f, 14.8f, 19f, 16f)
    moveTo(16.4f, 17.7f); curveTo(11.3f, 20.4f, 5.9f, 18.2f, 1.5f, 12f)
}

private fun PathBuilder.eye() {
    moveTo(1.5f, 12f); curveTo(4.9f, 7.2f, 8.4f, 5f, 12f, 5f)
    curveTo(15.6f, 5f, 19.1f, 7.2f, 22.5f, 12f)
    curveTo(19.1f, 16.8f, 15.6f, 19f, 12f, 19f)
    curveTo(8.4f, 19f, 4.9f, 16.8f, 1.5f, 12f); close()
    moveTo(15f, 12f); arcTo(3f, 3f, 0f, true, true, 9f, 12f)
    arcTo(3f, 3f, 0f, true, true, 15f, 12f)
}

private fun outlineIcon(name: String, pathBuilder: PathBuilder.() -> Unit) =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).path(
        stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f,
        strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round, pathBuilder = pathBuilder,
    ).build()

private fun filledIcon(name: String, pathBuilder: PathBuilder.() -> Unit) =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).path(
        fill = SolidColor(Color.Black), pathFillType = PathFillType.EvenOdd, pathBuilder = pathBuilder,
    ).build()
