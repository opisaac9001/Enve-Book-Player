package com.enve.app.ui.screens

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.app.data.hardcover.HardcoverCandidate
import com.enve.app.data.hardcover.HardcoverLibrarySnapshot
import com.enve.app.data.hardcover.HardcoverMatchState
import com.enve.app.data.hardcover.HardcoverReconciliationField
import com.enve.app.data.hardcover.HardcoverReconciliationItem
import com.enve.app.data.hardcover.HardcoverReconciliationRow
import com.enve.app.data.hardcover.HardcoverTransferBook
import com.enve.app.data.hardcover.HardcoverTransferDirection
import com.enve.app.ui.theme.EnveTheme
import com.enve.core.data.model.Book
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HardcoverComparisonUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun ratingConflictWaitsForDirectionAndExplicitApply() {
        val remote = HardcoverTransferBook(id = 7, title = "Winter Atlas", userBookId = 49, rating = 5.0)
        val field = HardcoverReconciliationField.RATING
        val row = HardcoverReconciliationRow(
            book = Book(id = "winter", title = "Winter Atlas"),
            candidate = HardcoverCandidate("winter", 7, listOf(7), "Saved link", true),
            remote = remote,
            snapshot = HardcoverLibrarySnapshot(null, 3.0, null, 7, null, null, false, false, true, false),
            state = HardcoverMatchState.LINKED,
            items = listOf(HardcoverReconciliationItem(field, 3.0, 5.0, null, null, null, null, null)),
            formats = 1,
        )
        val direction = mutableStateOf<HardcoverTransferDirection?>(null)
        val requests = mutableListOf<HardcoverTransferDirection?>()
        compose.setContent {
            EnveTheme(dynamicBackgroundEnabled = false) {
                HardcoverCompareRowCard(
                    row, mapOf(field to direction.value), mapOf(remote.id to remote), busy = false,
                    onDirection = { _, value -> direction.value = value },
                    onApply = { requests.add(direction.value) },
                    onApprove = {}, onReject = {}, onFind = {}, onRestore = {},
                )
            }
        }
        compose.onNodeWithText("Apply…").assertIsNotEnabled()
        compose.onNodeWithText("To Hardcover").performClick()
        compose.onNodeWithText("Apply…").assertIsEnabled()
        compose.onNodeWithText("Skip").performClick()
        compose.onNodeWithText("Apply…").assertIsNotEnabled()
        compose.onNodeWithText("To Enve").performClick()
        compose.onNodeWithText("Apply…").performClick()
        compose.runOnIdle { assertEquals(listOf(HardcoverTransferDirection.IMPORT), requests) }
    }
}
