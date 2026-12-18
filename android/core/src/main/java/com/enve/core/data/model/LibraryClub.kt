package com.enve.core.data.model

import kotlinx.serialization.Serializable

@Serializable
data class LibraryClub(val id: Int, val name: String, val host: Boolean)

@Serializable
data class LibraryClubAgenda(
    val clubId: Int,
    val bookId: Int,
    val title: String,
    val finishBy: String?,
    val startsAt: String?,
    val checkpoint: Int?,
    val name: String = "",
)

@Serializable
data class LibraryClubRoom(
    val id: Int,
    val name: String,
    val host: Boolean,
    val readers: Int,
    val restricted: Boolean,
    val ballot: List<LibraryClubNomination>,
    val current: LibraryClubRead?,
)

@Serializable
data class LibraryClubNomination(
    val id: Int,
    val bookId: Int,
    val title: String,
    val votes: Int,
    val mine: Boolean,
)

@Serializable
data class LibraryClubMeeting(
    val id: Int,
    val startsAt: String,
    val checkpoint: Int,
    val going: Int,
    val attending: Boolean,
)

@Serializable
data class LibraryClubRead(
    val id: Int,
    val bookId: Int,
    val title: String,
    val finishBy: String?,
    val progress: Int,
    val offline: Int,
    val posts: List<LibraryClubPost>,
    val olderCheckpoints: List<Int>,
    val meeting: LibraryClubMeeting? = null,
)

@Serializable
data class LibraryClubPost(
    val id: Int,
    val author: String,
    val body: String,
    val checkpoint: Int,
    val postedAt: String,
    val mine: Boolean,
)

@Serializable
data class LibraryClubPosts(val posts: List<LibraryClubPost>, val next: Int?)

@Serializable
data class LibraryClubPastPick(val id: Int, val title: String, val closedAt: String?)

@Serializable
data class LibraryClubArchive(val picks: List<LibraryClubPastPick>, val next: Int?)

@Serializable
data class LibraryClubBook(val id: Int, val title: String?, val authors: List<String>)
