package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*

internal val drawingColors = listOf(0xff151515, 0xff77797c, 0xff916044, 0xffef4444, 0xffff8626, 0xffffc400,
    0xff16a34a, 0xff00afa3, 0xff00b8e8, 0xff1473ff, 0xff594be7, 0xffa746dc, 0xffea388c, 0xffffffff).map { it.toInt() }

@Composable
internal fun DrawingHistory(canUndo: Boolean, canRedo: Boolean, undo: () -> Unit, redo: () -> Unit) {
    Row {
        IconBtn(R.drawable.sugar_undo, undo, contentDescription = stringResource(R.string.sugar_photo_undo),
            iconSize = 22.dp, tint = Dsh.colors.labelPrimary, enabled = canUndo)
        IconBtn(R.drawable.sugar_undo, redo, Modifier.scale(-1f, 1f), stringResource(R.string.board_redo),
            iconSize = 22.dp, tint = Dsh.colors.labelPrimary, enabled = canRedo)
    }
}

@Composable
internal fun DrawingToolbar(active: ImageTool, enabled: Boolean, shapes: Boolean, select: (ImageTool?) -> Unit) {
    val c = Dsh.colors
    Row(Modifier.widthIn(max = 226.dp).elevated(CircleShape).background(c.floating, CircleShape).padding(3.dp)) {
        for (tool in listOf(ImageTool.Browse, ImageTool.Pen, ImageTool.Label, null, ImageTool.Erase)) {
            val chosen = if (tool == null) shapes || active in markShapes else !shapes && active == tool
            DrawingButton(tool, chosen, enabled, Modifier.weight(1f)) { select(tool) }
        }
    }
}

@Composable
internal fun BoxScope.DrawingShapes(active: ImageTool, visible: Boolean, dismiss: () -> Unit, select: (ImageTool) -> Unit) {
    if (visible) Box(Modifier.matchParentSize().clickable(interactionSource = null, indication = null, onClick = dismiss))
    androidx.compose.animation.AnimatedVisibility(visible, Modifier.align(Alignment.TopCenter).offset(x = 38.dp, y = 4.dp)) {
        Column(Modifier.elevated(Radius.lg).background(Dsh.colors.floating, Radius.lg).padding(5.dp)) {
            markShapes.chunked(4).forEach { row ->
                Row {
                    row.forEach { item ->
                        DrawingButton(item, item == active, visible, Modifier.size(48.dp)) { select(item) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawingButton(tool: ImageTool?, chosen: Boolean, enabled: Boolean, modifier: Modifier, click: () -> Unit) {
    val c = Dsh.colors
    val name = stringResource(tool?.label ?: R.string.mark_shapes)
    val tint = if (chosen) c.selectedInk else c.labelPrimary
    Box(modifier.size(44.dp).semantics { contentDescription = name }
        .choiceTile(chosen, CircleShape, enabled, onClick = click), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(23.dp)) {
            val stroke = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            scale(size.width / 24f, pivot = Offset.Zero) {
                fun path(vararg p: Int) = drawPath(Path().apply {
                    moveTo(p[0].toFloat(), p[1].toFloat())
                    for (i in 2 until p.size step 2) lineTo(p[i].toFloat(), p[i+1].toFloat())
                }, tint, style = stroke)
                when (tool) {
                    null -> {
                        drawCircle(tint, 6f, Offset(9f, 9f), style = stroke)
                        drawRoundRect(c.floating, Offset(10f,10f), Size(11f,11f), CornerRadius(3f))
                        drawRoundRect(tint, Offset(10f,10f), Size(11f,11f), CornerRadius(3f), stroke)
                    }
                    ImageTool.Browse -> path(4,3,21,10,14,13,18,20,15,22,11,15,6,20,4,3)
                    ImageTool.Pen -> drawPath(Path().apply {
                        moveTo(2f,17f)
                        cubicTo(8f,17f, 14f,2f, 9f,4f)
                        cubicTo(3f,7f, 8f,24f, 14f,14f)
                        cubicTo(19f,5f, 15f,20f, 22f,14f)
                    }, tint, style = stroke)
                    ImageTool.Label -> { path(4,8,4,4,20,4,20,8); path(12,4,12,20); path(8,20,16,20) }
                    ImageTool.Erase -> { path(3,14,14,3,21,10,10,21,3,14); path(8,9,15,16); path(10,21,22,21) }
                    else -> drawImageMark(drawContext.canvas.nativeCanvas, Rect(0f,0f,24f,24f),
                        ImageMark(tool, Offset(.16f,.84f), Offset(.84f,.16f), tint.toArgb(), width = .075f))
                }
            }
        }
    }
}

@Composable
internal fun DrawingPalette(color: Int, enabled: Boolean, select: (Int) -> Unit) {
    val c = Dsh.colors
    val names = stringArrayResource(R.array.drawing_colors)
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        drawingColors.forEachIndexed { i, value ->
            val active = value == color
            Box(Modifier.size(40.dp).semantics { contentDescription = names[i] }
                .choiceTile(active, CircleShape, enabled) { select(value) }
                .padding(8.dp).background(Color(value), CircleShape)
                .border(Hairline, c.borderL2, CircleShape))
        }
    }
}

@Composable
internal fun BoxScope.DrawingWidth(width: Float, change: (Float) -> Unit) {
    val name = stringResource(R.string.sugar_photo_pen_width)
    DSlider(width, change, Modifier.align(Alignment.CenterStart).padding(start = 6.dp)
        .size(40.dp, 164.dp).shadow(3.dp, CircleShape).background(Dsh.colors.floating, CircleShape)
        .semantics { contentDescription = name }.layout { measurable, constraints ->
            val slider = measurable.measure(Constraints.fixed(constraints.maxHeight, constraints.maxWidth))
            layout(slider.height, slider.width) {
                slider.place((slider.height - slider.width) / 2, (slider.width - slider.height) / 2)
            }
        }.rotate(-90f), valueRange = 0.002f..0.033f)
}
