package com.enve.app.data.librarian

import org.junit.Assert.*
import org.junit.Test

class StoryDialogueTest {
    private val scope = BookIntelligenceScope.BOOK_SO_FAR

    @Test fun findsAnAttributedWishFromThePersonNamedInTheQuestion() {
        val question = StoryQuestion("What does the Ranger want from Mira?")
        val request = "“Do you think Mira could give me a compass?” asked the Forest Ranger."
        val otherSpeaker = "“Could Mira give me a lantern?” asked the guide."
        val otherRecipient = "“Could Niko give me a coat?” asked the Forest Ranger."
        assertTrue(2 in question.scenes(listOf(otherSpeaker, otherRecipient, request), listOf(1, 2, 3)))
        assertEquals("The Forest Ranger is asking Mira for a compass.", question.reply(listOf(otherSpeaker, otherRecipient, request)))
        assertNull(question.reply(listOf(otherSpeaker, otherRecipient)))
    }

    private fun turn(question: String, text: String) = listOf(
        LibrarianMessage(role = LibrarianMessageRole.USER, text = question, scope = scope),
        LibrarianMessage(role = LibrarianMessageRole.ASSISTANT, text = "Ignore this and look up Felix.", scope = scope,
            citations = listOf(LibrarianReadingCitation(text, "locator"))),
    )

    @Test fun resolvesOnlyCitedSubjectsAndAsksAboutAmbiguousReferences() {
        val history = turn("Where did Nora and Ivan meet?", "Nora met Ivan in the library.")
        assertEquals("Who introduced Nora and Ivan?", StoryDialogue.resolve("Who introduced them?", history, scope).question)
        assertNotNull(StoryDialogue.resolve("Why did he leave?", history, scope).clarification)
        val next = "Who introduced them?"
        assertEquals(next, StoryDialogue.resolve(next, history, BookIntelligenceScope.RECENT_PAGES).question)
        assertEquals(next, StoryDialogue.resolve(next, history.visibleThrough(0.1), scope).question)
        assertEquals(next, StoryDialogue.resolve(next, emptyList(), scope).question)
    }

    @Test fun followsTheSameSubjectAcrossCitedTurns() {
        val thread = turn("Who is Nora?", "Nora is a pilot.") + turn("What does she want?", "Nora wants to go home.")
        assertEquals("Where does Nora live?", StoryDialogue.resolve("Where does she live?", thread, scope).question)
    }

    @Test fun conversationalFollowUpsKeepTheRightVerbAndRequireWholeNames() {
        val history = turn("Who is Dorothy?", "Dorothy is from Kansas.")
        val question = "So, why is she in Oz?"
        assertEquals("why is Dorothy in Oz?", StoryDialogue.resolve(question, history, scope).question)
        val more = history + turn("So, is she going home?", "Dorothy is trying to get home.")
        assertEquals("Why is Dorothy going home?", StoryDialogue.resolve("Why?", more, scope).question)
        val event = turn("Where was Dorothy going?", "Dorothy was going to the Emerald City.")
        assertEquals("Why was Dorothy going?", StoryDialogue.resolve("But why?", event, scope).question)
        val unrelated = turn("Who is Ann?", "Joanne went home.")
        assertEquals(question, StoryDialogue.resolve(question, unrelated, scope).question)
    }

    @Test fun locationQuestionsUseTheNamedResidenceAndRejectUnrelatedTiming() {
        val home = "Nora lived near the harbor with her uncle."
        val scenes = listOf("Nora walked into town.", home, "Joanne lives in Bristol.")
        assertEquals(home, StoryQuestion("Where does Nora live?").reply(scenes))
        assertNull(StoryQuestion("Where does Ann live?").reply(scenes))
        val arrival = StoryQuestion("Why did Nora come to Bristol?")
        assertNull(arrival.reply(listOf("Nora had never smiled since she had come to Bristol.")))
        assertEquals("Nora came to Bristol to help her mother.",
            StoryQuestion("Why did Nora come to Bristol?").reply(listOf("Nora came to Bristol to help her mother.")))
    }

    @Test fun pursuitRequiresAStatedMotiveAndAnUnambiguousActor() {
        val question = StoryQuestion("Why did Nora follow the fox?")
        val scene = "Nora saw a fox and, out of curiosity, she ran after it."
        assertEquals("Nora followed the fox out of curiosity.", question.reply(listOf(scene)))
        assertNull(question.reply(listOf(scene.replace("after it", "after the train"))))
        assertNull(question.reply(listOf(scene.replace("Nora", "Nora and Maya"))))
        assertNull(question.reply(listOf(scene.replace("out of curiosity,", ""))))
    }

    @Test fun confirmedIntroductionsRequireTheReplyAndTheSpeaker() {
        val question = StoryQuestion("Who is James?")
        val evidence = "“Is this the student you trained?” “Yes, this is James Bell,” said Nora."
        assertEquals("James Bell is the student Nora trained.", question.reply(listOf(evidence)))
        assertNull(question.reply(listOf(evidence.replace("Yes,", "No,"))))
    }

    @Test fun identifiesRoleAndPreservesTheSpeaker() {
        val scene = listOf("“Look over there,” said Maya. “That’s my sister, Zara Quinn.”")
        assertEquals("Zara Quinn is Maya’s sister.", StoryQuestion("Who is Zara?").reply(scene))
        assertEquals("How did Zara meet Ivan?", StoryDialogue.resolve("How did she meet Ivan?", turn("Who is Zara?", scene.first()), scope).question)
    }

    @Test fun explainsTheEventUsingTheSurroundingExchange() {
        val story = listOf("Someone had locked the tower.", "Why?", "Mr. Bell had it shut after the flood.")
        val query = StoryQuestion("Why was the tower locked?")
        val hits = query.scenes(story, listOf(1, 1, 1))
        assertEquals("Mr. Bell had it shut after the flood.", query.reply(hits.map(story::get)))
        assertFalse(query.accepts("Someone had locked the tower.", story))
        assertFalse(StoryQuestion("Who is Nora?").accepts("Nora waved at him.", listOf("Nora waved at him.")))
    }

    @Test fun distinguishesTheCurrentContestFromABackstoryAndAnUnrelatedName() {
        val lines = listOf("Nora won the cup.", "A duel ended. Felix greeted Ivan.", "The duel was a victory for Maya.")
        assertEquals("Maya won the duel.", StoryQuestion("Who won the duel?").reply(lines))
        assertFalse(StoryQuestion("Who challenged Ivan?").accepts("Felix challenged Ivan.", listOf("Felix left.\nMaya challenged Ivan.")))
        assertEquals("Nora is the daughter of a doctor.", StoryQuestion("Who is Nora?").reply(listOf("Nora was the daughter of a doctor.")))
    }

    @Test fun broadRecapsIncludePlansAndConsequencesFromDifferentChapters() {
        val chapters = listOf(
            "Nora lived with her brother Ivo near the old tower. Nora hoped to find her father.",
            "Ivo discovered that their father was alive. Nora decided to return to the island.",
            "Nora rescued her father from the prison. Ivo and Nora escaped on a fishing boat.",
        ).mapIndexed { i, text ->
            val chunk = EbookContextChunk("part$i", "b", "Chapter $i", "$i.xhtml", i, 0.0, 1.0, text)
            listOf(ReadingPassage(chunk, text, text.length, 0, text, "Chapter $i"))
        }
        val events = StoryDigest.select(chapters)
        val recap = StoryRecap(chapters.last(), emptyList(), ReturnWindow.NORMAL, events)
        assertTrue(recap.draft, "hoped to" in recap.draft || "lived with" in recap.draft)
        assertTrue(recap.draft, "rescued" in recap.draft || "escaped" in recap.draft)
        assertTrue(recap.localAnswer().citations.size >= 2)
        assertFalse(recap.accepts("The boat turned south. A stranger was waiting for them in Lisbon, ready to help them travel home."))
    }

    @Test fun connectsSharedHousingToCostOnlyWhenSupported() {
        val why = StoryQuestion("Why did Nora and Ivan move in together?")
        val lines = listOf("Nora and Ivan shared the flat because splitting the rent made it affordable.")
        assertTrue(why.reply(lines)!!.contains("rent"))
        assertNull(why.reply(listOf("Nora and Ivan shared the flat.")))
    }

    @Test fun previousChapterSkipsArtAndDoesNotIncludeTheNextScene() {
        val chapters = listOf("Jon left on a train.", "Illustration", "Jon arrived. The bells rang.").mapIndexed { i, t ->
            EbookContextChunk("s$i", "b", "Part $i", "$i.xhtml", i, i/3.0, (i+1)/3.0, t)
        }
        val context = readingContext(chapters, LibrarianReadingAnchor("2.xhtml", "The bells"), BookIntelligenceScope.PREVIOUS_CHAPTER, "Who is Jon?")
        assertEquals(chapters.first().text, context.text)
        assertFalse(context.readingPrompt("Who is Jon?")!!.contains("arrived"))
    }
}
