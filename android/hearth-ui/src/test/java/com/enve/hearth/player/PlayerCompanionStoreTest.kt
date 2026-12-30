package com.enve.hearth.player

import com.enve.engine.companions.CompanionPdf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PlayerCompanionStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val pdf = CompanionPdf(bookId = 7, fileId = 11, title = "Maps", version = "2")

    @Test
    fun viewsAreRememberedPerAccountBookAndVersion() = runBlocking {
        val store = PlayerCompanionStore(File(folder.root, "player/companions.json"))
        val home = PlayerCompanionStore.key("home:42", pdf)
        val work = PlayerCompanionStore.key("work:42", pdf)
        val revised = PlayerCompanionStore.key("home:42", pdf.copy(version = "3"))

        store.save(home, CompanionView(page = 4, zoom = 2f))

        assertEquals(CompanionView(page = 4, zoom = 2f), store.load(home))
        assertEquals(CompanionView(), store.load(work))
        assertEquals(CompanionView(), store.load(revised))
        assertNotEquals(home, work)
        assertNotEquals(home, revised)
    }

    @Test
    fun reopeningTheStoreKeepsTheLatestView() = runBlocking {
        val file = File(folder.root, "player/companions.json")
        val key = PlayerCompanionStore.key("home:42", pdf)
        PlayerCompanionStore(file).save(key, CompanionView(page = 1, zoom = 1.5f))
        PlayerCompanionStore(file).save(key, CompanionView(page = 9, zoom = 3f))

        assertEquals(CompanionView(page = 9, zoom = 3f), PlayerCompanionStore(file).load(key))
    }

    @Test
    fun storeKeepsOnlyTheMostRecentViews() = runBlocking {
        val store = PlayerCompanionStore(File(folder.root, "player/companions.json"))
        repeat(PlayerCompanionStore.MAX_VIEWS + 5) { store.save("key-$it", CompanionView(page = it)) }

        assertEquals(CompanionView(), store.load("key-0"))
        assertEquals(CompanionView(page = PlayerCompanionStore.MAX_VIEWS + 4), store.load("key-${PlayerCompanionStore.MAX_VIEWS + 4}"))
    }

    @Test
    fun corruptFilesFallBackToTheFirstPage() = runBlocking {
        val file = File(folder.root, "player/companions.json").apply { parentFile?.mkdirs(); writeText("{not json") }

        assertEquals(CompanionView(), PlayerCompanionStore(file).load("anything"))
    }

    @Test
    fun restoredViewsAreClampedToTheDocument() {
        assertEquals(CompanionView(page = 2, zoom = 4f), CompanionView(page = 40, zoom = 9f).within(3))
        assertEquals(CompanionView(page = 0, zoom = 1f), CompanionView(page = -3, zoom = Float.NaN).within(3))
    }

    @Test
    fun zoomStepsStayWithinBounds() {
        assertEquals(1.25f, CompanionView().zoomed(1).zoom)
        assertEquals(1f, CompanionView().zoomed(-1).zoom)
        assertEquals(4f, CompanionView(zoom = 4f).zoomed(1).zoom)
        assertEquals(2f, CompanionView(zoom = 2.4f).zoomed(0).zoom)
    }

    @Test
    fun pageBitmapsStayWithinMemoryBounds() {
        assertEquals(1080 to 1397, companionBitmapSize(612, 792, 1080))
        val (width, height) = companionBitmapSize(612, 792, 20_000)
        assertTrue(width <= 4096 && height <= 4096)
        assertTrue(width.toLong() * height <= 12_000_000L)
        val (tallWidth, tallHeight) = companionBitmapSize(100, 100_000, 1080)
        assertTrue(tallHeight <= 4096 && tallWidth >= 1)
    }
}
