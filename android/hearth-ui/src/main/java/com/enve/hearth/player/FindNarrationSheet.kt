package com.enve.hearth.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.hearthDisplay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FindNarrationSheet(vm: HearthPlayerViewModel, onDismiss: () -> Unit) {
    val state by vm.findState.collectAsStateWithLifecycle()
    val palette = Hearth.palette
    val keyboard = LocalSoftwareKeyboardController.current
    var query by rememberSaveable(state.bookKey) { mutableStateOf(state.query) }
    var heardOnly by rememberSaveable(state.bookKey) { mutableStateOf(state.heardOnly) }
    val submit = {
        keyboard?.hide()
        vm.findNarration(query, heardOnly)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.bgElevated,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.XL).padding(bottom = Hearth.Spacing.XXL),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
        ) {
            Text("Find in audiobook", style = hearthDisplay(22.sp, FontWeight.SemiBold), color = palette.text)
            OutlinedTextField(
                value = query,
                onValueChange = { query = it.take(FindNarrationPolicy.MAX_QUERY) },
                label = { Text("Words you heard") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit() }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = palette.text,
                    unfocusedTextColor = palette.text,
                    focusedBorderColor = palette.ember,
                    unfocusedBorderColor = palette.hairline,
                    focusedLabelColor = palette.ember,
                    unfocusedLabelColor = palette.textSecondary,
                    cursorColor = palette.ember,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).toggleable(value = heardOnly, role = Role.Checkbox, onValueChange = { heardOnly = it }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = heardOnly,
                        onCheckedChange = null,
                        colors = CheckboxDefaults.colors(
                            checkedColor = palette.ember,
                            uncheckedColor = palette.textSecondary,
                            checkmarkColor = palette.onEmber,
                        ),
                    )
                    Spacer(Modifier.width(Hearth.Spacing.S))
                    Text("Only what I've heard", style = HearthText.Body, color = palette.text)
                }
                TextButton(
                    onClick = submit,
                    enabled = !state.searching && FindNarrationPolicy.normalize(query).length >= FindNarrationPolicy.MIN_QUERY,
                ) { Text("Search", color = palette.ember) }
            }
            if (!heardOnly) {
                Text("Results may include parts you haven't reached yet.", style = HearthText.Caption, color = palette.textSecondary)
            }
            state.returnToMs?.let { back ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = vm::returnFromNarration) { Text("Return to ${fmt(back)}", color = palette.ember) }
                    TextButton(onClick = vm::keepNarrationPlace) { Text("Stay here", color = palette.textSecondary) }
                }
            }
            if (state.searched || state.searching) {
                Text(coverageText(state), style = HearthText.Caption, color = palette.textSecondary)
            }
            state.notice?.let { Text(it, style = HearthText.Caption, color = palette.statusError) }
            if (state.searched && state.hits.isEmpty() && state.coverage != NarrationCoverage.NONE) {
                Text("No matches.", style = HearthText.Body, color = palette.textSecondary)
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                items(state.hits, key = { it.key }) { hit ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button, onClickLabel = "Play from here") { vm.jumpToNarration(hit) }
                            .padding(vertical = Hearth.Spacing.S),
                    ) {
                        Text(
                            listOfNotNull(fmt(hit.startMs), hit.label).joinToString(" · "),
                            style = HearthText.Caption,
                            color = palette.ember,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(hit.text, style = HearthText.Body, color = palette.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (state.next != null) {
                    item(key = "more") {
                        TextButton(onClick = vm::moreNarration, enabled = !state.searching) { Text("More results", color = palette.ember) }
                    }
                }
            }
        }
    }
}

private fun coverageText(state: FindNarrationUiState): String {
    if (state.searching) return "Searching…"
    val scope = state.untilMs?.let { " up to ${fmt(it)}" } ?: " in the whole book"
    return when (state.coverage) {
        NarrationCoverage.LIBRARY -> "Searched Enve Library narration text$scope."
        NarrationCoverage.NARRATION -> "Searched timed narration on this device$scope."
        NarrationCoverage.CHAPTERS -> "No narration text for this book. Searched chapter titles$scope."
        NarrationCoverage.NONE -> "This book has no narration text or chapters to search."
    }
}
