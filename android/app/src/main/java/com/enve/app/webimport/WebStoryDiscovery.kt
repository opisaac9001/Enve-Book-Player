package com.enve.app.webimport

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

internal object WebStoryDiscovery {
    private const val MAX_QUERY_LENGTH = 200
    private val base = "https://www.royalroad.com".toHttpUrl()

    val royalRoadTrending: HttpUrl = base.newBuilder().addPathSegments("fictions/trending").build()

    val royalRoadRising: HttpUrl = base.newBuilder().addPathSegments("fictions/rising-stars").build()

    fun royalRoadSearch(query: String): HttpUrl? {
        val title = query.trim().replace(Regex("\\s+"), " ").take(MAX_QUERY_LENGTH)
        if (title.isEmpty() || title.any { it.isISOControl() }) return null
        return base.newBuilder().addPathSegments("fictions/search").addQueryParameter("title", title).build()
    }
}

@Composable
internal fun WebStoryDiscoveryCard(onBrowse: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val search = WebStoryDiscovery.royalRoadSearch(query)
    ImportCard {
        Overline("Find on Royal Road")
        ImportTextField(
            label = null,
            value = query,
            onValueChange = { query = it },
            placeholder = "Story title",
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { search?.let { onBrowse(it.toString()) } }),
        )
        QuietButton("Search", onClick = { search?.let { onBrowse(it.toString()) } }, modifier = Modifier.fillMaxWidth())
        QuietButton("Browse trending", onClick = { onBrowse(WebStoryDiscovery.royalRoadTrending.toString()) }, modifier = Modifier.fillMaxWidth())
        QuietButton("Rising stars", onClick = { onBrowse(WebStoryDiscovery.royalRoadRising.toString()) }, modifier = Modifier.fillMaxWidth())
        Text(
            "Opens Royal Road in the browser. Open a story and import the page you're viewing to preview it. Nothing is requested until you search or browse.",
            style = HearthText.Caption,
            color = Hearth.palette.textSecondary,
        )
    }
}
