package com.enve.app.ui.screens.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.enve.hearth.design.EmberAccent
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.parseHexColor
import kotlin.math.roundToInt

internal object SelectionPalettePlacement {
    fun y(
        selectionTop: Int,
        selectionBottom: Int,
        paletteHeight: Int,
        containerHeight: Int,
        topLimit: Int,
        bottomLimit: Int,
        gapAbove: Int,
        gapBelow: Int,
    ): Int {
        val above = selectionTop - gapAbove - paletteHeight
        if (above >= topLimit) return above
        val below = selectionBottom + gapBelow
        if (below + paletteHeight <= containerHeight - bottomLimit) return below
        val roomAbove = selectionTop - topLimit
        val roomBelow = containerHeight - bottomLimit - selectionBottom
        val highest = topLimit
        val lowest = (containerHeight - bottomLimit - paletteHeight).coerceAtLeast(highest)
        return if (roomAbove >= roomBelow) highest else lowest
    }
}

@Composable
internal fun Modifier.anchoredToSelection(bounds: ReaderSelectionBounds): Modifier {
    val density = LocalDensity.current
    val topInset = WindowInsets.statusBars.getTop(density)
    val bottomInset = WindowInsets.navigationBars.getBottom(density)
    return layout { measurable, constraints ->
        val margin = 16.dp.roundToPx()
        val palette = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0, maxWidth = constraints.maxWidth - margin * 2))
        layout(constraints.maxWidth, constraints.maxHeight) {
            val y = SelectionPalettePlacement.y(
                selectionTop = bounds.top.roundToInt(),
                selectionBottom = bounds.bottom.roundToInt(),
                paletteHeight = palette.height,
                containerHeight = constraints.maxHeight,
                topLimit = topInset + margin,
                bottomLimit = bottomInset + margin,
                gapAbove = 12.dp.roundToPx(),
                gapBelow = 28.dp.roundToPx(),
            )
            palette.place((constraints.maxWidth - palette.width) / 2, y)
        }
    }
}

@Composable
internal fun ReaderSelectionPalette(
    inks: List<String>,
    meanings: List<InkMeaning>,
    selectedInk: String?,
    onInk: (String) -> Unit,
    onNote: () -> Unit,
    onDefine: () -> Unit,
    onTranslate: (() -> Unit)?,
    onShare: () -> Unit,
    onVoiceNote: () -> Unit,
    modifier: Modifier = Modifier,
    more: @Composable () -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else 28.dp)
    Row(
        modifier.clip(shape)
            .background(palette.bgElevated.copy(alpha = if (eink.active) 1f else 0.98f))
            .border(1.dp, palette.hairline, shape)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = Hearth.Spacing.S, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        inks.forEach { hex ->
            val meaning = ReaderNotebook.meaningFor(hex, meanings)
            InkMeaningSwatch(hex, meaning, selected = selectedInk.equals(hex, ignoreCase = true)) { onInk(hex) }
        }
        Box(Modifier.padding(horizontal = Hearth.Spacing.XS).width(1.dp).height(24.dp).background(palette.hairline))
        more()
        PaletteAction(Icons.Outlined.Edit, "Note", onNote)
        PaletteAction(Icons.AutoMirrored.Outlined.MenuBook, "Define", onDefine)
        onTranslate?.let { PaletteAction(Icons.Outlined.Translate, "Translate", it) }
        PaletteAction(Icons.Outlined.Share, "Share", onShare)
        PaletteAction(Icons.Outlined.Mic, "Voice note", onVoiceNote)
    }
}

@Composable
private fun PaletteAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    Column(
        Modifier.clip(shape).clickable(role = Role.Button, onClickLabel = label, onClick = onClick)
            .padding(horizontal = Hearth.Spacing.S, vertical = Hearth.Spacing.XS),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null, tint = palette.textSecondary, modifier = Modifier.size(21.dp))
        Text(label, style = HearthText.Overline, color = palette.textSecondary)
    }
}

@Composable
internal fun InkMeaningSwatch(hex: String, meaning: InkMeaning?, selected: Boolean, onClick: () -> Unit) {
    val palette = Hearth.palette
    val label = meaning?.label ?: annotationInkName(hex)
    Box(
        Modifier.size(44.dp).clip(RoundedCornerShape(Hearth.Radius.Inner))
            .clickable(role = Role.Button, onClickLabel = "Mark as $label", onClick = onClick)
            .semantics { contentDescription = if (selected) "$label, last used" else label },
        contentAlignment = Alignment.Center,
    ) {
        InkGlyph(hex, meaning?.shape, size = 26.dp, outline = if (selected) palette.ember else palette.hairline, selected = selected)
    }
}

@Composable
internal fun InkGlyph(hex: String?, shape: InkShape?, size: Dp, outline: Color, selected: Boolean = false) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val fill = when {
        hex == null -> palette.textSecondary
        eink.monochrome -> palette.bg
        else -> parseHexColor(hex) ?: EmberAccent
    }
    val stroke = if (eink.monochrome) palette.text else outline
    Canvas(Modifier.size(size)) {
        val path = inkPath(shape ?: InkShape.CIRCLE)
        drawPath(path, fill)
        drawPath(path, stroke, style = Stroke(if (selected) 2.dp.toPx() else 1.dp.toPx()))
        if (eink.monochrome && shape != null) drawPath(inkPath(shape, inset = 0.32f), palette.text)
    }
}

private fun DrawScope.inkPath(shape: InkShape, inset: Float = 0.08f): Path {
    val side = size.minDimension
    val pad = side * inset
    val origin = Offset((size.width - side) / 2f + pad, (size.height - side) / 2f + pad)
    val box = Size(side - pad * 2, side - pad * 2)
    return Path().apply {
        when (shape) {
            InkShape.CIRCLE -> addOval(androidx.compose.ui.geometry.Rect(origin, box))
            InkShape.SQUARE -> addRect(androidx.compose.ui.geometry.Rect(origin, box))
            InkShape.TRIANGLE -> {
                moveTo(origin.x + box.width / 2f, origin.y)
                lineTo(origin.x + box.width, origin.y + box.height)
                lineTo(origin.x, origin.y + box.height)
                close()
            }
            InkShape.DIAMOND -> {
                moveTo(origin.x + box.width / 2f, origin.y)
                lineTo(origin.x + box.width, origin.y + box.height / 2f)
                lineTo(origin.x + box.width / 2f, origin.y + box.height)
                lineTo(origin.x, origin.y + box.height / 2f)
                close()
            }
        }
    }
}
