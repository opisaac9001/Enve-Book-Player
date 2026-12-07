package com.enve.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.app.data.librarian.LibrarianReadingCitation
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.hearthDisplay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibrarianPassageSheet(
    citation: LibrarianReadingCitation,
    onDismiss: () -> Unit,
    onOpenInBook: (() -> Unit)?,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val sheet = rememberModalBottomSheetState()
    val scope = rememberCoroutineScope()
    ModalBottomSheet(
        sheetState = sheet,
        onDismissRequest = onDismiss,
        containerColor = palette.bgElevated,
        contentColor = palette.text,
        shape = if (eink.sharpCorners) RectangleShape else RoundedCornerShape(
            topStart = Hearth.Radius.Card,
            topEnd = Hearth.Radius.Card,
        ),
        dragHandle = null,
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.72f)) {
            val expanded = sheet.currentValue == SheetValue.Expanded
            val resizeLabel = if (expanded) "Collapse passage" else "Expand passage"
            Box(
                Modifier.align(Alignment.CenterHorizontally).size(width = 72.dp, height = 48.dp)
                    .clickable(role = Role.Button) {
                        scope.launch { if (expanded) sheet.partialExpand() else sheet.expand() }
                    }
                    .semantics { contentDescription = resizeLabel },
                contentAlignment = Alignment.Center,
            ) {
                Spacer(Modifier.size(34.dp, 4.dp).background(palette.textSecondary, RoundedCornerShape(2.dp)))
            }
            Row(
                Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Overline("Source passage", modifier = Modifier.weight(1f), color = palette.ember)
                if (onOpenInBook != null) {
                    TextButton(onClick = onOpenInBook) {
                        Text("Open in book", style = HearthText.Label, color = palette.ember)
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close passage", tint = palette.text)
                }
            }
            HorizontalDivider(color = palette.hairline)
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                citation.title?.takeIf(String::isNotBlank)?.let { title ->
                    Text(title, modifier = Modifier.semantics { heading() }, style = HearthText.BookTitle, color = palette.text)
                }
                Text(
                    citation.excerpt,
                    style = hearthDisplay(19.sp, if (eink.boldText) FontWeight.Medium else FontWeight.Normal),
                    lineHeight = 29.sp,
                    color = palette.text,
                )
            }
        }
    }
}
