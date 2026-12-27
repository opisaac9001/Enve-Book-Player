package com.enve.storyteller

import com.enve.storyteller.dto.StorytellerBookDto
import com.enve.storyteller.dto.StorytellerCollectionDto
import com.enve.storyteller.dto.StorytellerUserDto
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StorytellerCollectionTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val privateCollection = json.decodeFromString(StorytellerCollectionDto.serializer(),
        """{"uuid":"group","name":"Orbit","public":0,"users":[{"id":"self"},{"id":"other","username":"friend"}]}""")

    @Test fun missingPermissionChangedAccountAndCreateOnlyAreDistinct() {
        val user = json.decodeFromString(StorytellerUserDto.serializer(),
            """{"id":"self","permissions":{"collectionCreate":true,"bookList":true}}""")
        val access = StorytellerAccess(user.id, user.permissions)
        assertFalse(access.editBooks)
        access.checkWrite("self", create = true)
        assertThrows(IllegalStateException::class.java) { access.checkWrite("self") }
        assertThrows(IllegalStateException::class.java) { access.checkWrite("another", create = true) }
        assertFalse(StorytellerUserDto().permissions.bookUpdate)
    }

    @Test fun privateUpdateRetainsOtherUsersWithoutDuplicatingActiveAccount() {
        val body = collectionDetails(" Revised ", "New", false, "self", privateCollection)
        assertEquals(json.parseToJsonElement("""{"name":"Revised","description":"New","users":["other"]}"""), body)
        assertThrows(IllegalStateException::class.java) {
            collectionDetails("Revised", "New", true, "self", privateCollection)
        }
        assertThrows(IllegalStateException::class.java) {
            collectionDetails("Revised", "New", false, "self", privateCollection.copy(users = null))
        }
        assertThrows(IllegalStateException::class.java) {
            collectionDetails("Revised", "New", false, "outsider", privateCollection)
        }
        val created = collectionDetails("New", "", false, "self")
        assertEquals(JsonPrimitive(false), created["public"])
        val shared = privateCollection.copy(visibility = JsonPrimitive(true), users = emptyList())
        assertEquals(setOf("name", "description"), collectionDetails("Revised", "", true, "self", shared).keys)
    }

    @Test fun collectionMembershipUsesBookRelationsAndOnlySendsTheSelectedPair() {
        val book = json.decodeFromString(StorytellerBookDto.serializer(),
            """{"uuid":"book","collections":[{"uuid":"group"},{"uuid":"other"}]}""")
        assertTrue(privateCollection.containsBook(book))
        assertFalse(privateCollection.copy(uuid = "another").containsBook(book))
        assertEquals(json.parseToJsonElement("""{"collections":["group"],"books":["book"]}"""),
            collectionMembership(privateCollection.uuid, book.uuid))
    }
}
