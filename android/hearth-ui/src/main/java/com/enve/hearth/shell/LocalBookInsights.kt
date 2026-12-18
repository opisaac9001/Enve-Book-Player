package com.enve.hearth.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import com.enve.core.data.model.Book

val LocalBookInsights = staticCompositionLocalOf<(@Composable (Book?, () -> Unit) -> Unit)?> { null }
