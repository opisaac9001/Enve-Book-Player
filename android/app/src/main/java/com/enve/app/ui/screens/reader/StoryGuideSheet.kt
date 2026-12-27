package com.enve.app.ui.screens.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.app.data.librarian.StoryGuide
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.hearthDisplay
import kotlinx.coroutines.CancellationException
import org.readium.r2.shared.publication.Locator

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StoryGuideSheet(
    selection: Locator,
    lookup: suspend (Locator) -> StoryGuide?,
    open: (Locator) -> Unit,
    dismiss: () -> Unit,
) {
    val palette = Hearth.palette
    var result by remember(selection) { mutableStateOf<StoryGuide?>(null) }
    var loading by remember(selection) { mutableStateOf(true) }
    LaunchedEffect(selection) {
        result = try {
            lookup(selection)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        loading = false
    }

    var exploring by remember(selection) { mutableStateOf(false) }
    val sections = result?.sections.orEmpty()
    if (exploring) {
        StoryEncyclopediaSheet(sections, selection.text.highlight) { exploring = false }
        return
    }

    ModalBottomSheet(
        onDismissRequest = dismiss,
        containerColor = palette.bgElevated,
        contentColor = palette.text,
        shape = if (Hearth.eink.sharpCorners) RectangleShape else RoundedCornerShape(
            topStart = Hearth.Radius.Card,
            topEnd = Hearth.Radius.Card,
        ),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Overline("Story Guide", modifier = Modifier.weight(1f), color = palette.ember)
                IconButton(onClick = dismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close Story Guide")
                }
            }
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    selection.text.highlight.orEmpty().trim(),
                    style = HearthText.BookTitle,
                    modifier = Modifier.semantics { heading() },
                )
                val guide = result
                val status = when {
                    loading -> "Checking earlier passages on this device…"
                    guide == null -> "Couldn’t locate this selection in the book."
                    guide.count == 0 && guide.previousSectionsOnly -> "No matches found in earlier sections."
                    guide.count == 0 -> "No earlier mentions found before this selection."
                    guide.count == 1 -> "${guide.kind} · 1 earlier mention"
                    else -> "${guide.kind} · ${guide.count} earlier mentions"
                }
                Text(status, style = HearthText.Body, color = palette.textSecondary)
                if (sections.isNotEmpty()) {
                    androidx.compose.material3.TextButton(onClick = { exploring = true }) {
                        Text("Explore people, places and terms", color = palette.ember)
                    }
                }
                if (guide != null && guide.mentions.isNotEmpty()) {
                    if (guide.previousSectionsOnly) {
                        Text("Only earlier sections are included.", style = HearthText.Label, color = palette.textSecondary)
                    }
                    val mentions = guide.mentions
                    Overline("First mention")
                    Passage(mentions.first()) { dismiss(); open(it) }
                    if (mentions.size > 1) {
                        Overline("Recent passages")
                        mentions.drop(1).asReversed().forEach { mention ->
                            Passage(mention) { dismiss(); open(it) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Passage(mention: StoryGuide.Mention, open: (Locator) -> Unit) {
    val palette = Hearth.palette
    Column(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Open passage in book") {
            open(mention.locator())
        }.padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(mention.chapter, style = HearthText.Label, color = palette.ember, modifier = Modifier.weight(1f))
            Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, tint = palette.ember)
        }
        Text(
            mention.excerpt,
            style = hearthDisplay(18.sp, if (Hearth.eink.boldText) FontWeight.Medium else FontWeight.Normal),
            lineHeight = 27.sp,
        )
    }
}
