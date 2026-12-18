package com.enve.app.onboarding

import com.enve.core.data.model.BookSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SetupLinkTest {
    @Test
    fun acceptsBareProviderLinks() {
        assertEquals(SetupLink.AUDIOBOOKSHELF, SetupLink.parse("enve-book://setup/audiobookshelf"))
        assertEquals(SetupLink.GRIMMORY, SetupLink.parse("enve-book://setup/grimmory"))
    }

    @Test
    fun acceptsTheProvidersOwnServer() {
        val abs = SetupLink.parse("enve-book://setup/audiobookshelf?server=https%3A%2F%2Fbooks.envemedia.com")
        assertEquals(BookSource.AUDIOBOOKSHELF, abs?.source)
        assertEquals("https://books.envemedia.com", abs?.serverUrl)
        val grimmory = SetupLink.parse("enve-book://setup/grimmory?server=https%3A%2F%2Fread.envemedia.com")
        assertEquals(BookSource.GRIMMORY, grimmory?.source)
        assertEquals("https://read.envemedia.com", grimmory?.serverUrl)
    }

    @Test
    fun rejectsEverythingElse() {
        listOf(
            "enve-book://setup/grimmory?server=https%3A%2F%2Fbooks.envemedia.com",
            "enve-book://setup/audiobookshelf?server=https%3A%2F%2Fread.envemedia.com",
            "enve-book://setup/audiobookshelf?server=http%3A%2F%2Fbooks.envemedia.com",
            "enve-book://setup/audiobookshelf?server=https%3A%2F%2Fbooks.envemedia.com%2F",
            "enve-book://setup/audiobookshelf?server=https%3A%2F%2Fbooks.envemedia.com%3A443",
            "enve-book://setup/audiobookshelf?server=https%3A%2F%2Fuser%40books.envemedia.com",
            "enve-book://setup/audiobookshelf?server=https%3A%2F%2Fbooks.envemedia.com.evil.example",
            "enve-book://setup/audiobookshelf?server=https%3A%2F%2Fbooks.envemedia.com%2Fapi",
            "enve-book://setup/audiobookshelf?server=https%3A%2F%2Fbooks.envemedia.com%3Ftoken%3Dx",
            "enve-book://setup/audiobookshelf?server=https%3A%2F%2Fbooks.envemedia.com&username=me",
            "enve-book://setup/audiobookshelf?server=https%3A%2F%2Fbooks.envemedia.com&server=https%3A%2F%2Fbooks.envemedia.com",
            "enve-book://setup/audiobookshelf?password=secret",
            "enve-book://setup/audiobookshelf?",
            "enve-book://setup/audiobookshelf?server=",
            "enve-book://setup/audiobookshelf#fragment",
            "enve-book://setup/audiobookshelf/",
            "enve-book://setup/audiobookshelf/extra",
            "enve-book://setup/komga",
            "enve-book://setup",
            "enve-book://user@setup/audiobookshelf",
            "enve-book://setup:1/audiobookshelf",
            "enve-book://club/audiobookshelf",
            "enve://setup/audiobookshelf",
            "https://setup/audiobookshelf",
            "not a uri",
        ).forEach { assertNull(it, SetupLink.parse(it)) }
    }
}
