package com.enve.hearth.clubs

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.enve.engine.clubs.LibraryClubException
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Stable
internal class ClubRequests(private val scope: CoroutineScope, private val clearAccess: (() -> Unit)? = null) {
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun run(action: suspend () -> Unit) {
        if (busy) return
        error = null
        busy = true
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: LibraryClubException) {
                if (failure.accessChanged) clearAccess?.invoke()
                error = failure.message
            } catch (_: Exception) {
                error = "Couldn’t reach Book Clubs. Check your Enve Library connection and refresh."
            } finally {
                busy = false
            }
        }
    }
}

internal fun clubDate(timestamp: String, time: Boolean = false): String {
    val formatter = if (time) DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        else DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
    return try {
        formatter.withZone(ZoneId.systemDefault()).format(Instant.parse(timestamp))
    } catch (_: java.time.DateTimeException) {
        "Date unavailable"
    }
}

@Composable
internal fun LibraryClubPage(
    title: String,
    requests: ClubRequests,
    back: () -> Unit,
    refresh: () -> Unit,
    body: @Composable ColumnScope.() -> Unit,
) {
    val palette = Hearth.palette
    BackHandler(onBack = back)
    Column(
        Modifier.fillMaxSize().background(palette.bg).statusBarsPadding().navigationBarsPadding().imePadding(),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = back) { Text("Back") }
            TextButton(onClick = refresh, enabled = !requests.busy) { Text("Refresh") }
        }
        if (requests.busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = palette.ember)
        requests.error?.let { Text(it, Modifier.padding(horizontal = 20.dp), color = palette.statusError) }
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(title, Modifier.semantics { heading() }, color = palette.text, style = HearthText.ScreenTitle)
            body()
        }
    }
}

@Composable
internal fun ClubPanel(body: @Composable ColumnScope.() -> Unit) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    Column(
        Modifier.fillMaxWidth().background(palette.bgElevated, shape)
            .border(1.dp, if (Hearth.eink.active) palette.text else palette.hairline, shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = body,
    )
}

@Composable
internal fun ClubActions(body: @Composable RowScope.() -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), content = body)
}

@Composable
internal fun ClubCaption(text: String) {
    Text(text, color = Hearth.palette.textSecondary, style = HearthText.Caption)
}
