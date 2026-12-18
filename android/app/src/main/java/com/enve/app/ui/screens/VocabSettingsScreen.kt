package com.enve.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.enve.app.ui.screens.reader.LanguagePacks
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.app.ui.components.ScreenBackButton
import com.enve.app.ui.components.SettingsCard
import com.enve.app.ui.components.SettingsScreenLayout
import com.enve.app.ui.theme.DS
import com.enve.app.ui.theme.EnveTheme
import com.enve.app.ui.theme.rememberAdaptiveMetrics
import com.enve.app.ui.theme.scaled
import com.enve.app.viewmodel.VocabViewModel
import com.enve.hearth.design.hearthDisplay
import com.enve.hearth.shell.profileViewModel
import kotlinx.coroutines.launch

@Composable
fun VocabSettingsScreen(
    onBack: () -> Unit,
    viewModel: VocabViewModel = profileViewModel(),
) {
    val s by viewModel.settings.collectAsStateWithLifecycle()
    val hub by viewModel.hub.collectAsStateWithLifecycle()
    var showingPacks by rememberSaveable { mutableStateOf(false) }
    if (showingPacks) LanguagePacks(session = profileViewModel(), close = { showingPacks = false })
    val scope = rememberCoroutineScope()
    val colors = EnveTheme.colors
    val metrics = rememberAdaptiveMetrics()

    SettingsScreenLayout(animatedBackground = EnveTheme.dynamicBackgroundEnabled) {
        Column(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .widthIn(max = 640.dp)
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DS.Spacing.LG.scaled(metrics)),
            verticalArrangement = Arrangement.spacedBy(DS.Spacing.MD.scaled(metrics)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = DS.Spacing.SM.scaled(metrics)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ScreenBackButton(onClick = onBack)
                Text(
                    text = "Vocabulary Settings",
                    style = hearthDisplay(22.sp),
                    color = colors.primaryText,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = DS.Spacing.MD.scaled(metrics)),
                )
            }

            VocabOverline("Daily review", Modifier.padding(start = DS.Spacing.XXS, top = DS.Spacing.SM))
            SettingsCard {
                StepperRow(
                    title = "New words per day",
                    caption = "Due cards come first, with up to 20 cards per session.",
                    value = s.dailyNewLimit,
                ) { scope.launch { viewModel.setDailyNewLimit(it) } }
                SettingsDivider()
                ToggleRow(
                    title = "Shuffle order",
                    caption = "Mix the order of cards instead of oldest first.",
                    checked = s.shuffleQueue,
                ) { scope.launch { viewModel.setShuffleQueue(it) } }
            }

            VocabOverline("Cards", Modifier.padding(start = DS.Spacing.XXS, top = DS.Spacing.SM))
            SettingsCard {
                ToggleRow(
                    title = "Sentence first",
                    caption = "Show the sentence with the word hidden, and recall the word before revealing.",
                    checked = s.showSentenceFirst,
                ) { scope.launch { viewModel.setShowSentenceFirst(it) } }
            }

            VocabOverline("While reading", Modifier.padding(start = DS.Spacing.XXS, top = DS.Spacing.SM))
            SettingsCard {
                ToggleRow(
                    title = "Save every lookup",
                    caption = "Each word you define in the reader is added to Vocabulary automatically.",
                    checked = s.autoLog,
                ) { scope.launch { viewModel.setAutoLog(it) } }
                SettingsDivider()
                ToggleRow(
                    title = "Offline dictionary only",
                    caption = "Use downloaded dictionaries. When off, missing words may be sent to dictionaryapi.dev.",
                    checked = s.offlineOnly,
                ) { scope.launch { viewModel.setOfflineOnly(it) } }
            }

            Text(
                text = "Review intervals grow from one day to two weeks. Extra practice keeps your review dates.",
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = colors.tertiaryText,
                modifier = Modifier.padding(horizontal = DS.Spacing.XXS),
            )
            VocabOverline("Bilingual reading")
            VocabQuietButton("Language packs", onClick = { showingPacks = true })
            Text(
                "Download languages before reading offline. Open Bilingual reading from the reader’s More menu.",
                fontSize = 12.sp,
                color = colors.secondaryText,
            )
            VocabularyExportButton(hub.entries, hub.bookTitles)
            Spacer(Modifier.height(DS.Spacing.XXL))
        }
    }
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(
        thickness = 0.5.dp,
        color = EnveTheme.colors.separator.copy(alpha = 0.6f),
        modifier = Modifier.padding(horizontal = DS.Spacing.LG),
    )
}

@Composable
private fun ToggleRow(
    title: String,
    caption: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    val colors = EnveTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = DS.Spacing.LG, vertical = DS.Spacing.SM),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            Modifier
                .weight(1f)
                .padding(end = DS.Spacing.MD),
        ) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = colors.primaryText)
            Text(
                text = caption,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = colors.tertiaryText,
                modifier = Modifier.padding(top = DS.Spacing.XXS),
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = colors.onAccent,
                checkedTrackColor = colors.accent,
                uncheckedThumbColor = colors.primaryText,
                uncheckedTrackColor = colors.secondaryBackground,
                uncheckedBorderColor = colors.tertiaryText,
            ),
        )
    }
}

@Composable
private fun StepperRow(
    title: String,
    caption: String,
    value: Int,
    onChange: (Int) -> Unit,
) {
    val colors = EnveTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = DS.Spacing.LG, vertical = DS.Spacing.SM),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            Modifier
                .weight(1f)
                .padding(end = DS.Spacing.MD),
        ) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = colors.primaryText)
            Text(
                text = caption,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = colors.tertiaryText,
                modifier = Modifier.padding(top = DS.Spacing.XXS),
            )
        }
        IconButton(
            onClick = { onChange((value - 5).coerceAtLeast(0)) },
            enabled = value > 0,
            modifier = Modifier.size(44.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Remove,
                contentDescription = "Fewer new words",
                tint = if (value > 0) colors.secondaryText else colors.tertiaryText,
            )
        }
        Text(
            text = "$value",
            style = hearthDisplay(18.sp),
            color = colors.primaryText,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(min = 36.dp),
        )
        IconButton(
            onClick = { onChange((value + 5).coerceAtMost(100)) },
            enabled = value < 100,
            modifier = Modifier.size(44.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Add,
                contentDescription = "More new words",
                tint = if (value < 100) colors.secondaryText else colors.tertiaryText,
            )
        }
    }
}
