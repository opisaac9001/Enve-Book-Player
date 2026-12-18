package com.enve.app.ui.screens.reader

import com.enve.core.data.local.FamilyProfileRole
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ReaderAnnotation
import com.enve.engine.profiles.ProfilesUiState

internal fun ProfilesUiState.canShareReaderPassage(profileId: String, current: Boolean, retired: Boolean): Boolean =
    current && !retired && !switching && !locked && activeProfileId == profileId &&
        profiles.any { it.id == profileId && it.role == FamilyProfileRole.ADULT }

internal fun ReaderAnnotation.canShareWithLibrary(account: String, copyKey: String): Boolean =
    !connectionUnresolved && connectionId == account && "$account:$bookId" == copyKey &&
        bookId.toIntOrNull()?.let { it > 0 } == true && selectedText.isNotBlank() && deletedAt == null &&
        (providerSource == "local" || providerSource.equals(BookSource.ENVE_LIBRARY.name, ignoreCase = true))
