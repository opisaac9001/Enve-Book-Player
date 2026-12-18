package com.enve.app.data.vocab

enum class StarDictPack(
    val language: String,
    val sha256: String,
    val approximateMegabytes: Int,
) {
    ENGLISH("English", "2800f630d2975ea29a7b5763e7d79ed71dab9abcc6157534d75c7cd721e8b64b", 22),
    FINNISH("Finnish", "fe228840cb10ecb6f4668ebad98f594c4f9229ef5d76a9babca2fcee6f49f5e9", 22),
    FRENCH("French", "86a5f3c7e4734ec1cb0013fa32486cfb1c962b7b331b850d0b8a60d71f01f026", 3),
    GERMAN("German", "830edffc02d9750cb48027c94f54e9a34bb2e4a1dbc76f47d0a64347f101d8ca", 7),
    SPANISH("Spanish", "8bfc767dceb72a64d9fb573792263ec7e0c513f8cba21f5c3e6e389f1f0ee3b4", 5);

    val slug: String get() = "wiktionary-${name.lowercase()}"

    val url: String get() = "$DOWNLOAD_BASE/$language-English%20Wiktionary%20dictionary%20stardict.tar.gz"

    val approximateBytes: Long get() = approximateMegabytes * MEBIBYTE

    val maxDownloadBytes: Long get() = (approximateMegabytes + maxOf(2, approximateMegabytes / 2)) * MEBIBYTE

    val maxUnpackedBytes: Long get() = maxOf(64 * MEBIBYTE, maxDownloadBytes * 8)

    companion object {
        private const val MEBIBYTE = 1024L * 1024L
        private const val PINNED_COMMIT = "be0cfb8d614470bc8b9d9006ddff8b921cd5c2e3"
        private const val DOWNLOAD_BASE =
            "https://raw.githubusercontent.com/Vuizur/Wiktionary-Dictionaries/$PINNED_COMMIT"
        const val SOURCE_URL = "https://github.com/Vuizur/Wiktionary-Dictionaries/tree/$PINNED_COMMIT"
        const val LICENSE_NAME = "CC BY-SA 4.0"
        const val LICENSE_URL = "https://creativecommons.org/licenses/by-sa/4.0/"
        const val CREDIT = "Definitions by Wiktionary contributors, compiled by Vuizur."
    }
}
