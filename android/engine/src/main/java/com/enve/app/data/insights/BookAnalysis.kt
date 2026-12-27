package com.enve.app.data.insights

import android.content.res.AssetManager
import com.enve.core.data.model.Book
import kotlinx.serialization.Serializable
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class InsightBook(val book: Book, val analysis: BookAnalysis) {
    val id: String get() = insightBookKey(book)
}

fun insightBookKey(book: Book) = listOf(book.source.name, book.connectionId.orEmpty(), book.id)
    .joinToString("") { it.length.toString() + ":" + it }

@Serializable
data class InsightSection(val title: String, val words: Int, val difficulty: Double, val terms: List<String>) {
    fun minutes(pace: Int) = words.toDouble() / pace * (0.8 + difficulty / 250)
}

@Serializable
data class BookAnalysis(
    val language: String,
    val words: Int,
    val sentences: Int,
    val dialogue: Double,
    val rarity: Double?,
    val diversity: Double,
    val difficulty: Double,
    val sections: List<InsightSection>,
    val histogram: List<Int>,
    val samples: List<Double>,
    val counts: Map<String, Int>,
    val forms: Map<String, List<String>>,
) {
    val mean: Double get() = words.toDouble() / sentences.coerceAtLeast(1)
}

class InsightLexicon(language: String, bytes: ByteArray) {
    private val table = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    private val common = when (language) {
        "en" -> "a an the this that these those and or but as to for of in on from by with into about at up out over down after before if than so when then while here there where who whom whose what why how which it its he him his she her hers i my me mine you your yours we us our they them their all any each other some every no not nor only too more most very just now also once can could should would may might must will shall do does did done have has had be is are was were been being get go say said like one two i'm it's he's she's don't didn't can't"
        "sv" -> "i och att det som en den av är för med till var på inte om ett han men har de jag henne hon du sin sitt vi ni dem sig så från eller hade ha vara blev blir här nu där när då efter ut in över bara vad alla hans ett också skulle kan kunde ska än upp vid mig min mot mycket hur detta"
        "fi" -> "ja on ei että se hän oli mutta niin myös kun kuin tai vain ovat oli sitä olla joka minä sen tämän sekä yksi ne nyt hänellä me jos siitä jo sitten mitä tässä tämä nämä voi voi hänen minun sinä meidän hänet koko vielä siis eikä kuin ollut sitä sen siitä jossa oli vaan sitten kaikki"
        "fr" -> "le la les un une de des du et à a en au aux pour par ce cette ces il elle je tu nous vous ils elles son sa ses leur être est était sont pas ne que qui dans sur avec ou mais y se me te plus tout comme si faire avait avoir on lui mon ma mes sans bien même très aussi dont où encore"
        "de" -> "der die das dem den des ein eine einer einen einem und oder aber mit in zu für von auf es ist war sind sein sie er ich wir du ihr im am an auch sich nicht so als wie noch nach aus um bei nur schon man haben hat hatte da wenn werden wird kann dann mich mir dass bis vor durch"
        "es" -> "el la las los un una unos unas de del a al y o por para en con sin sobre que como si no más pero su sus mi mis tu tus se me te él ella yo nos es fue era son ha había lo le les este esta eso ese ser estar hacer tener ya cuando donde todo muy también entre porque"
        else -> ""
    }.split(' ').toSet()
    val supported: Boolean get() = table.capacity() > 0
    fun isCommon(word: String) = word.lowercase() in common

    fun zipf(word: String): Double? {
        if (!supported) return null
        var hash = 14695981039346656037uL.toLong()
        for (b in word.lowercase().toByteArray()) hash = (hash xor (b.toLong() and 255)) * 1099511628211L
        val key = hash ushr 10
        var low = 0
        var high = table.capacity() / 8
        while (low < high) {
            val mid = (low + high) ushr 1
            val row = table.getLong(mid * 8)
            val candidate = row ushr 10
            if (candidate == key) return (row and 1023) / 100.0
            if (candidate < key) low = mid + 1 else high = mid
        }
        return null
    }

    companion object {
        val languages = setOf("en", "es", "fr", "de", "sv", "fi")

        fun load(assets: AssetManager, language: String): InsightLexicon {
            val data = if (language in languages) {
                assets.open("insights/ReadingFrequency-$language.bin").use { it.readBytes() }
            } else byteArrayOf()
            return InsightLexicon(language, data)
        }
    }
}
