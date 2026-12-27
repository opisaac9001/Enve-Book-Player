package com.enve.app.webimport

import kotlinx.serialization.Serializable

@Serializable
internal data class StoryArchive(
    val format: String,
    val version: Int,
    val device: String,
    val books: List<PortableStory>,
    val rules: List<StoryRule>,
    val deletions: List<StoryDeletion> = emptyList(),
    val shelf: Map<String, StoryShelfChange> = emptyMap(),
)

@Serializable
internal data class StoryDeletion(
    val book: String,
    val mark: String,
    val modified: Long,
)

@Serializable
internal data class PortableStory(
    val id: String,
    val title: String,
    val author: String,
    val chapters: List<StorySection>,
    val follow: StorySubscription?,
    val marks: List<StoryMark>,
    val rules: List<StoryRule>,
    val modified: Long,
    val cover: String?,
    val source: String?,
    val recentPlaces: List<StoryMark> = emptyList(),
)

@Serializable
internal data class StorySection(
    val id: String,
    val title: String,
    val text: String,
    val url: String?,
    val local: Boolean,
    val annotations: List<StoryVisual>? = null,
)

@Serializable
internal data class StorySubscription(
    val kind: String,
    val url: String,
    val feed: String?,
    val automatic: Boolean,
    val filter: String,
    val unread: List<String>,
)

@Serializable
internal data class StoryMark(
    val id: String,
    val kind: String,
    val chapter: String,
    val fraction: Double,
    val percent: Double,
    val quote: String,
    val before: String,
    val after: String,
    val note: String,
    val title: String,
    val color: String,
    val modified: Long,
)

@Serializable
internal data class StoryRule(
    val id: String,
    val from: String,
    val to: String,
    val matchCase: Boolean,
    val enabled: Boolean,
)
