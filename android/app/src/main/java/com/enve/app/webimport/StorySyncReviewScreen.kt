package com.enve.app.webimport

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton
import com.enve.hearth.design.ScreenHeader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StorySyncReviewScreen(transfer: StoryTransfer, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val palette = Hearth.palette
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<StorySyncState?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    fun run(block: suspend () -> String?) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                message = block()
                state = transfer.review()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: "Something went wrong."
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(transfer) { state = transfer.review() }

    Column(
        Modifier
            .fillMaxSize()
            .background(palette.bg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(bottom = Hearth.Spacing.XL),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.L),
    ) {
        ScreenHeader(
            title = "Sync review",
            overline = "Story library",
            trailing = { QuietButton(text = "Done", onClick = onBack) },
        )
        Column(
            Modifier.padding(horizontal = Hearth.Spacing.XL),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
        ) {
            val current = state ?: StorySyncState()
            if (current.deferred > 0) {
                Text(
                    "${current.deferred} removal${if (current.deferred == 1) "" else "s"} from other devices will be applied after the open book is closed and the library syncs again.",
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
            }
            Overline("Conflicts", Modifier.semantics { heading() })
            if (current.conflicts.isEmpty()) {
                Text("No conflicts. Both versions are always kept when devices disagree.", style = HearthText.Caption, color = palette.textSecondary)
            }
            current.conflicts.asReversed().forEach { conflict ->
                ImportCard {
                    Text(conflict.title, style = HearthText.Body, color = palette.text)
                    Text(conflict.detail, style = HearthText.Caption, color = palette.textSecondary)
                    QuietButton(text = "Dismiss", onClick = { run { transfer.dismiss(conflict.id); null } })
                }
            }
            Overline("Removed by sync", Modifier.semantics { heading() })
            if (current.removed.isEmpty()) {
                Text("Nothing has been removed by sync.", style = HearthText.Caption, color = palette.textSecondary)
            }
            current.removed.asReversed().forEach { removal ->
                val mark = removal.mark
                ImportCard {
                    Text(removal.title, style = HearthText.Body, color = palette.text)
                    Text(
                        listOf(mark.kind.replaceFirstChar(Char::uppercase), mark.note.ifBlank { mark.quote }.take(160))
                            .filter(String::isNotBlank).joinToString(": "),
                        style = HearthText.Caption,
                        color = palette.textSecondary,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
                        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                    ) {
                        QuietButton(text = "Restore", onClick = { run { transfer.recover(removal.key) } })
                        QuietButton(text = "Keep removed", onClick = { run { transfer.dismiss(removal.key); null } })
                    }
                }
            }
            if (busy) Text(
                "Working…",
                style = HearthText.Caption,
                color = palette.textSecondary,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            message?.let {
                Text(it, style = HearthText.Body, color = palette.text, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
    }
}
