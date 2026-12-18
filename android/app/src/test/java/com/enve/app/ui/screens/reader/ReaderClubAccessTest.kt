package com.enve.app.ui.screens.reader

import com.enve.core.data.local.FamilyProfile
import com.enve.core.data.local.FamilyProfileRole
import com.enve.core.data.model.ReaderAnnotation
import com.enve.engine.profiles.ProfilesUiState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderClubAccessTest {
    private val profiles = ProfilesUiState(
        activeProfileId = "first",
        profiles = listOf(
            FamilyProfile("first", "Owner", FamilyProfileRole.ADULT),
            FamilyProfile("second", "Member", FamilyProfileRole.ADULT),
            FamilyProfile("third", "Child", FamilyProfileRole.CHILD),
        ),
    )

    @Test
    fun sharingRequiresTheCurrentUnlockedAdultRuntime() {
        assertTrue(profiles.canShareReaderPassage("first", current = true, retired = false))
        assertFalse(profiles.canShareReaderPassage("first", current = true, retired = true))
        assertFalse(profiles.canShareReaderPassage("first", current = false, retired = false))
        assertFalse(profiles.canShareReaderPassage("second", current = true, retired = false))
        assertFalse(profiles.copy(activeProfileId = "third").canShareReaderPassage("third", true, false))
        assertFalse(profiles.copy(locked = true).canShareReaderPassage("first", true, false))
        assertFalse(profiles.copy(switching = true).canShareReaderPassage("first", true, false))
    }

    @Test
    fun identicalBookIdsInOtherLibrariesCannotShareAnExcerpt() {
        val text = ReaderAnnotation("highlight", "3", connectionId = "home", selectedText = "A long letter", providerSource = "enve_library")
        assertTrue(text.canShareWithLibrary("home", "home:3"))
        assertFalse(text.canShareWithLibrary("work", "work:3"))
        assertFalse(text.canShareWithLibrary("home", "home:4"))
        assertFalse(text.copy(connectionUnresolved = true).canShareWithLibrary("home", "home:3"))
        assertFalse(text.copy(deletedAt = 1L).canShareWithLibrary("home", "home:3"))
        assertFalse(text.copy(providerSource = "bookorbit").canShareWithLibrary("home", "home:3"))
        assertFalse(text.copy(selectedText = "", note = "Private note").canShareWithLibrary("home", "home:3"))
    }
}
