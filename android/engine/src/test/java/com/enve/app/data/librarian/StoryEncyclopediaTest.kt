package com.enve.app.data.librarian

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class StoryEncyclopediaTest {
    @Test fun profilesOnlyConnectNamesWhenTheEvidenceArrives() = runBlocking {
        val chapters = listOf(
            "Arrival" to "Mara said hello to Otto. Otto waved in Grey City.",
            "Departure" to "Mara, also known as Wren, met her brother Otto. Wren asked for help.",
            "Return" to "Otto asked for passage to Grey City.",
            "Crossing" to "The Council met. The Council argued.",
        )
        val first = StoryEncyclopedia.build(chapters.take(1))
        assertTrue(first.all { it.connections.isEmpty() })
        val entries = StoryEncyclopedia.build(chapters)
        val profile = entries.single { it.name == "Mara" }
        assertEquals(listOf("Wren"), profile.aliases)
        assertEquals(1, profile.timeline.size)
        assertEquals("Otto · brother of Mara", profile.connections.single().relationship)
        assertFalse(profile.recent)
        assertTrue(entries.single { it.name == "Otto" }.recent)
        assertEquals("Places", entries.single { it.name == "Grey City" }.kind)
        assertEquals("Groups", entries.single { it.name == "Council" }.kind)
    }

    @Test fun evidenceMustRelateTheNamedPair() = runBlocking {
        val events = listOf(
            "River" to "Mara waved to Otto. Mara asked Otto about his sister. Otto said hi to Mara. Mara did not betray Otto. Mara rescued Otto? If Mara rescued Otto, everyone would know.",
            "Storm" to "Mara said hello. Mara rescued Otto from the river.",
            "Home" to "Otto is Mara’s brother. Otto nodded to Mara.",
        )
        val first = StoryEncyclopedia.build(events.take(1))
        assertTrue(first.all { it.connections.isEmpty() })
        val rescue = StoryEncyclopedia.build(events.take(2)).single { it.name == "Mara" }
        assertEquals("Mara rescued Otto", rescue.connections.single().action)
        assertTrue(rescue.portrait.text.contains("rescued"))
        val both = StoryEncyclopedia.build(events)
        for (entry in both.filter { it.name in listOf("Mara", "Otto") }) {
            val link = entry.connections.single()
            assertEquals("Otto · brother of Mara", link.relationship)
            assertEquals("Home", link.evidence?.chapter)
            assertEquals("Storm", link.event?.chapter)
        }
    }

    @Test fun meetingsKeepTheirSettingAndActivityWhenTheRelationshipChanges() = runBlocking {
        val chapters = listOf(
            "Errands" to "It was Monday morning. Mara was looking for a gift. Mara met Otto at the store. He was stocking shelves. Otto waved.",
            "Later" to "Mara and Otto met again at the dock. Otto is Mara’s brother. Mara rescued Otto.",
        )
        val first = StoryEncyclopedia.build(chapters.take(1)).single { it.name == "Mara" }.connections.single()
        assertEquals("It was Monday morning. Mara was looking for a gift. Mara met Otto at the store. He was stocking shelves.", first.meeting?.text)
        assertNull(first.relationship)
        val both = StoryEncyclopedia.build(chapters).single { it.name == "Otto" }.connections.single()
        assertEquals(first.meeting, both.meeting)
        assertEquals("Otto · brother of Mara", both.relationship)
        assertEquals("Mara rescued Otto", both.action)
    }

    @Test fun meetingDoesNotLinkThePeopleToAWeekdayOrStore() = runBlocking {
        val scene = "On Monday, Mara first met Otto at Grey Market while buying bread."
        val entries = StoryEncyclopedia.build(listOf("Town" to scene))
        val link = entries.single { it.name == "Mara" }.connections.single()
        assertEquals("Otto", link.name)
        assertEquals(scene, link.meeting?.text)
    }

    @Test fun introductionInAStudyInScarletUsesTheEarlierScene() = runBlocking {
        val location = "Near the further end a low arched passage branched away from it and led to the chemical laboratory."
        val work = "I’ve found it,” he shouted to my companion, running towards us with a test-tube in his hand."
        val introduction = "“Dr. Watson, Mr. Sherlock Holmes,” said Stamford, introducing us."
        val first = listOf("Chapter I" to "$location $work $introduction Holmes replied. Oh! Oh! Mr. Holmes laughed.")
        val entries = StoryEncyclopedia.build(first)
        val profile = entries.single { it.name == "Sherlock Holmes" }
        assertTrue("Holmes" in profile.aliases)
        assertFalse(entries.any { it.name in setOf("Oh", "Dr", "Mr", "Holmes") })
        val link = profile.connections.single()
        assertEquals("Watson", link.name)
        assertEquals("$location … $work … $introduction", link.meeting?.text)
    }

    @Test fun pronounsRequireOneSubjectAndASetting() = runBlocking {
        val context = "Mara went shopping on Monday. She met Otto at the store while buying bread."
        val link = StoryEncyclopedia.build(listOf("Town" to context)).single { it.name == "Mara" }.connections.single()
        assertEquals(context, link.meeting?.text)
        val unclear = "Mara and Ada went shopping on Monday. She met Otto at the store. Ada thought Mara rescued Otto."
        assertTrue(StoryEncyclopedia.build(listOf("Town" to unclear)).all { it.connections.isEmpty() })
    }

    @Test fun keepsDialogueDistinctFromAConfirmedRelationship() = runBlocking {
        val dialogue = "“We are going to be the best of friends,” said Gilbert, jubilantly. “We were born to be good friends, Anne."
        val text = "Anne replied. Anne stood up. Gilbert laughed. Gilbert looked at her. $dialogue"
        val link = StoryEncyclopedia.build(listOf("Chapter XXXVIII" to text)).single { it.name == "Anne" }.connections.single()
        assertNull(link.relationship)
        assertEquals(dialogue, link.event?.text)
    }

    @Test fun separatesChaptersAndSkipsEditorialSpoilers() {
        val body = "Preface\nThe ending is revealed here.\nCHAPTER I.\n" + "Mara walked home. ".repeat(6) +
            "\nCHAPTER II.\nOtto arrived.\n*** END OF THE PROJECT GUTENBERG EBOOK ***"
        val sections = StoryChapters.sections("Volume", body)
        assertEquals(listOf("Chapter I.", "Chapter II."), sections.map { it.first })
        assertFalse(sections.toString().contains("ending"))
        assertEquals("Otto arrived.", sections.last().second)
    }

    @Test fun breakfastInPrideAndPrejudiceKeepsTimeAndPurpose() = runBlocking {
        val scene = "ON Saturday morning Elizabeth and Mr. Collins met for breakfast a few minutes before the others appeared; and he took the opportunity of paying the parting civilities which he deemed indispensably necessary."
        val entries = StoryEncyclopedia.build(listOf("Rosings" to scene))
        val link = entries.single { it.name == "Elizabeth" }.connections.single()
        assertEquals("Collins", link.name)
        assertEquals(scene, link.meeting?.text)
        assertNull(link.relationship)
    }
}
