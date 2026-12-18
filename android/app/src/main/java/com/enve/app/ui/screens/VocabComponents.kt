package com.enve.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import com.enve.app.ui.theme.EnveColorScheme
import com.enve.app.ui.theme.LocalEnveColors
import com.enve.hearth.design.Hearth
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.app.ui.theme.EnveTheme
import com.enve.app.ui.theme.eink

@Composable
internal fun VocabularyTheme(content: @Composable () -> Unit) {
    val palette = Hearth.palette
    val colors = EnveColorScheme(
        background = palette.bg,
        cardBackground = palette.bgElevated,
        secondaryBackground = palette.bgSunken,
        primaryText = palette.text,
        secondaryText = palette.textSecondary,
        tertiaryText = palette.textTertiary,
        placeholderText = palette.textTertiary,
        separator = palette.hairline,
        accent = palette.ember,
        onAccent = palette.readableOnEmber,
    )
    CompositionLocalProvider(LocalEnveColors provides colors, content = content)
}

internal val VocabSage: Color
    @Composable get() = Hearth.palette.statusOK
internal val VocabWine: Color
    @Composable get() = Hearth.palette.statusError

@Composable
internal fun VocabOverline(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(),
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.4.sp,
        color = EnveTheme.colors.secondaryText,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

@Composable
internal fun VocabPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = EnveTheme.colors
    val eink = EnveTheme.eink
    val shape = if (eink.sharpCorners) RoundedCornerShape(6.dp) else RoundedCornerShape(999.dp)
    if (eink.suppressGradients) {
        OutlinedButton(
            onClick = onClick,
            enabled = enabled,
            shape = shape,
            border = BorderStroke(1.5.dp, colors.primaryText),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = colors.primaryText,
                disabledContentColor = colors.tertiaryText,
            ),
            modifier = modifier.heightIn(min = 56.dp),
        ) {
            Text(text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
    } else {
        Button(
            onClick = onClick,
            enabled = enabled,
            shape = shape,
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accent,
                contentColor = colors.onAccent,
                disabledContainerColor = colors.accent.copy(alpha = 0.35f),
                disabledContentColor = colors.onAccent.copy(alpha = 0.6f),
            ),
            modifier = modifier.heightIn(min = 56.dp),
        ) {
            Text(text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
internal fun VocabQuietButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = EnveTheme.colors
    val eink = EnveTheme.eink
    val shape = if (eink.sharpCorners) RoundedCornerShape(6.dp) else RoundedCornerShape(999.dp)
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = shape,
        border = BorderStroke(1.dp, if (eink.suppressGradients) colors.primaryText else colors.separator),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = colors.primaryText,
            disabledContentColor = colors.tertiaryText,
        ),
        modifier = modifier.heightIn(min = 52.dp),
    ) {
        Text(text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}
