package com.enve.app.ui.screens.reader

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.app.data.reader.ReaderPlace
import com.enve.app.viewmodel.ReaderViewModel
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderRecentPlacesSheet(vm: ReaderViewModel) {
    val state by vm.places.collectAsStateWithLifecycle()
    if (!state.showSheet) return
    val palette = Hearth.palette
    ModalBottomSheet(
        onDismissRequest = { vm.showRecentPlaces(false) },
        shape = if (Hearth.eink.sharpCorners) RectangleShape else BottomSheetDefaults.ExpandedShape,
        containerColor = palette.bgElevated,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.XL).padding(bottom = Hearth.Spacing.XXL),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
        ) {
            Overline("Recent places")
            Text(
                "Enve keeps the place you leave when you jump with contents, search, notes, links or the progress bar.",
                style = HearthText.Caption,
                color = palette.textSecondary,
            )
            if (state.places.isEmpty()) {
                Text("No jumps in this book yet.", style = HearthText.Body, color = palette.textSecondary)
            } else {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(state.places, key = { "${it.savedAt}:${it.locatorJson.hashCode()}" }) { place ->
                        RecentPlaceRow(place, onOpen = { vm.goToRecentPlace(place) })
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentPlaceRow(place: ReaderPlace, onOpen: () -> Unit) {
    val palette = Hearth.palette
    val title = placeTitle(place)
    val detail = "${(place.progression * 100).roundToInt()}% · ${
        DateUtils.getRelativeTimeSpanString(place.savedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
    }"
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClickLabel = "Return to this place", onClick = onOpen)
            .padding(vertical = Hearth.Spacing.S),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.History, contentDescription = null, tint = palette.textSecondary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(Hearth.Spacing.M))
        Column(Modifier.weight(1f)) {
            Text(title, style = HearthText.Body, color = palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(detail, style = HearthText.Caption, color = palette.textSecondary)
        }
    }
}

internal fun placeTitle(place: ReaderPlace): String = place.label.ifBlank { "Earlier place" }
