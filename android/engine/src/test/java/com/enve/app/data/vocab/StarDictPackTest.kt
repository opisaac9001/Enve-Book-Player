package com.enve.app.data.vocab

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StarDictPackTest {

    @Test
    fun packsUsePinnedHttpsGitHubRawUrls() {
        for (pack in StarDictPack.entries) {
            val url = pack.url.toHttpUrl()
            assertTrue(url.isHttps)
            assertEquals("raw.githubusercontent.com", url.host)
            assertEquals(
                listOf(
                    "Vuizur",
                    "Wiktionary-Dictionaries",
                    "be0cfb8d614470bc8b9d9006ddff8b921cd5c2e3",
                    "${pack.language}-English Wiktionary dictionary stardict.tar.gz",
                ),
                url.pathSegments,
            )
        }
    }

    @Test
    fun packsHaveExpectedLanguagesAndHashes() {
        assertEquals(
            mapOf(
                "English" to "2800f630d2975ea29a7b5763e7d79ed71dab9abcc6157534d75c7cd721e8b64b",
                "Finnish" to "fe228840cb10ecb6f4668ebad98f594c4f9229ef5d76a9babca2fcee6f49f5e9",
                "French" to "86a5f3c7e4734ec1cb0013fa32486cfb1c962b7b331b850d0b8a60d71f01f026",
                "German" to "830edffc02d9750cb48027c94f54e9a34bb2e4a1dbc76f47d0a64347f101d8ca",
                "Spanish" to "8bfc767dceb72a64d9fb573792263ec7e0c513f8cba21f5c3e6e389f1f0ee3b4",
            ),
            StarDictPack.entries.associate { it.language to it.sha256 },
        )
    }

    @Test
    fun limitsLeaveHeadroomOverApproximateSize() {
        for (pack in StarDictPack.entries) {
            assertTrue(pack.maxDownloadBytes > pack.approximateBytes)
            assertTrue(pack.maxUnpackedBytes >= pack.maxDownloadBytes)
        }
    }

    @Test
    fun slugsAreUniqueAndFilesystemSafe() {
        val slugs = StarDictPack.entries.map { it.slug }
        assertEquals(slugs.size, slugs.toSet().size)
        assertTrue(slugs.all { it.matches(Regex("[a-z0-9-]+")) })
    }

    @Test
    fun creditsNameSourceAndLicense() {
        assertTrue(StarDictPack.CREDIT.contains("Wiktionary contributors"))
        assertTrue(StarDictPack.CREDIT.contains("Vuizur"))
        assertEquals("CC BY-SA 4.0", StarDictPack.LICENSE_NAME)
        assertTrue(StarDictPack.SOURCE_URL.startsWith("https://github.com/Vuizur/Wiktionary-Dictionaries"))
    }
}
