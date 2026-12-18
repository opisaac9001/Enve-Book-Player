package com.enve.app.webimport

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.hearthUI

@Composable
internal fun ImportCard(content: @Composable ColumnScope.() -> Unit) {
    val palette = Hearth.palette
    val shape = importCardShape()
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(palette.bgElevated)
            .border(1.dp, palette.hairline, shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
        content = content,
    )
}

@Composable
internal fun ImportErrorText(message: String) {
    Text(message, style = HearthText.Caption, color = Hearth.palette.statusError)
}

@Composable
internal fun importCardShape(): Shape = if (Hearth.eink.sharpCorners) RectangleShape else RoundedCornerShape(Hearth.Radius.Inner)

@Composable
internal fun ImportTextField(
    label: String?,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    enabled: Boolean = true,
    singleLine: Boolean = true,
    minHeight: Dp = 0.dp,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    val palette = Hearth.palette
    val shape = importCardShape()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        label?.let { Overline(it) }
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = minHeight)
                .alpha(if (enabled || Hearth.eink.active) 1f else 0.6f)
                .clip(shape)
                .background(palette.bgElevated)
                .border(1.dp, palette.hairline, shape)
                .padding(horizontal = 14.dp, vertical = 13.dp),
            contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart,
        ) {
            if (value.isEmpty() && placeholder.isNotEmpty()) {
                Text(placeholder, style = hearthUI(15.sp), color = palette.textTertiary)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                enabled = enabled,
                singleLine = singleLine,
                textStyle = hearthUI(15.sp).copy(color = palette.text),
                cursorBrush = SolidColor(palette.ember),
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
