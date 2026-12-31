package com.enve.app.ui.screens

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntSize
import com.enve.app.ui.screens.reader.comicPageBadge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ComicInspectGeometryTest {
    private val viewport = Size(1000f, 1600f)

    private fun page(name: String, image: IntSize, bounds: Rect, slot: Rect = bounds) =
        ComicInspectPage(File(name), image, slot, bounds)

    private val single = page("one", IntSize(2000, 3200), Rect(0f, 0f, 1000f, 1600f))

    @Test
    fun screenAndLayoutPointsRoundTripThroughZoom() {
        val scene = ComicInspectScene(viewport, listOf(single), scale = 2.5f, offset = Offset(120f, -80f))
        val point = Offset(310f, 990f)
        val back = ComicInspectGeometry.toScreen(ComicInspectGeometry.toLayout(point, scene), scene)
        assertEquals(point.x, back.x, 0.01f)
        assertEquals(point.y, back.y, 0.01f)
        assertEquals(Offset(500f, 800f), ComicInspectGeometry.toLayout(Offset(500f, 800f), ComicInspectScene(viewport, listOf(single))))
    }

    @Test
    fun pixelModeMapsOneImagePixelToOneLensPixel() {
        val density = ComicInspectGeometry.density(single, ComicInspectPower.PIXEL, scale = 3f)
        assertEquals(2f, density, 0f)
        assertEquals(1, ComicInspectGeometry.sample(single, density))
        val region = ComicInspectGeometry.region(Offset(500f, 800f), Size(600f, 300f), density)
        assertEquals(300f, region.width, 0.001f)
        val tiles = ComicInspectGeometry.tiles(single, region, density)
        assertTrue(tiles.isNotEmpty())
        tiles.forEach { placement ->
            assertEquals(placement.source.width.toFloat(), placement.target.width, 0.01f)
            assertEquals(placement.source.height.toFloat(), placement.target.height, 0.01f)
        }
    }

    @Test
    fun magnifiedModesFollowZoomAndSampleDownLargeScans() {
        val scan = page("scan", IntSize(8000, 12800), Rect(0f, 0f, 1000f, 1600f))
        val density = ComicInspectGeometry.density(scan, ComicInspectPower.X2, scale = 1f)
        assertEquals(2f, density, 0f)
        assertEquals(4, ComicInspectGeometry.sample(scan, density))
        assertEquals(8f, ComicInspectGeometry.density(scan, ComicInspectPower.X4, scale = 2f), 0f)
        assertEquals(1, ComicInspectGeometry.sample(scan, 8f))
    }

    @Test
    fun tilesStayInsideTheImageAndTheVisibleSlot() {
        val cropped = page("crop", IntSize(1000, 3000), Rect(0f, -700f, 1000f, 2300f), slot = Rect(0f, 0f, 1000f, 1600f))
        val region = ComicInspectGeometry.region(Offset(980f, 1590f), Size(600f, 300f), 1f)
        val tiles = ComicInspectGeometry.tiles(cropped, region, 1f)
        assertTrue(tiles.isNotEmpty())
        tiles.forEach { placement ->
            assertTrue(placement.source.right <= 1000)
            assertTrue(placement.source.bottom <= 3000)
            assertTrue(placement.source.left >= 0 && placement.source.top >= 0)
            assertTrue(placement.source.top < 2300 + ComicInspectGeometry.TILE)
        }
        val outside = ComicInspectGeometry.region(Offset(500f, 5000f), Size(600f, 300f), 1f)
        assertTrue(ComicInspectGeometry.tiles(cropped, outside, 1f).isEmpty())
    }

    @Test
    fun spreadKeepsDisplayOrderForRightToLeft() {
        val files = spreadDisplayOrder(listOf(4, 5), isRtl = true).map { File("page-$it") }
        val pages = comicInspectPages(
            files = files,
            sizes = listOf(IntSize(1000, 1600), IntSize(1000, 1600)),
            viewport = Size(2000f, 1600f),
            singleScale = ContentScale.Fit,
        )
        assertEquals(listOf("page-5", "page-4"), pages.map { it.file.name })
        assertTrue(pages[0].bounds.right <= pages[1].bounds.left)
        val scene = ComicInspectScene(Size(2000f, 1600f), pages)
        assertEquals("page-5", ComicInspectGeometry.pageAt(scene, Offset(200f, 800f))?.file?.name)
        assertEquals("page-4", ComicInspectGeometry.pageAt(scene, Offset(1800f, 800f))?.file?.name)
        assertEquals(Rect(0f, 0f, 2000f, 1600f), scene.extent)
    }

    @Test
    fun unavailablePagesAreLeftOutOfTheScene() {
        val pages = comicInspectPages(
            files = listOf(File("a"), File("b")),
            sizes = listOf(null, IntSize(1000, 1600)),
            viewport = Size(2000f, 1600f),
            singleScale = ContentScale.Fit,
        )
        assertEquals(listOf("b"), pages.map { it.file.name })
        assertEquals(1000f, pages.single().slot.left, 0f)
    }

    @Test
    fun lensSitsAboveTheFingerAndFlipsBelowNearTheTop() {
        val lens = Size(600f, 300f)
        val above = ComicInspectGeometry.lensOrigin(Offset(500f, 900f), lens, viewport, gap = 100f, margin = 24f)
        assertEquals(Offset(200f, 500f), above)
        val below = ComicInspectGeometry.lensOrigin(Offset(40f, 120f), lens, viewport, gap = 100f, margin = 24f)
        assertEquals(Offset(24f, 220f), below)
    }

    @Test
    fun overviewMapsRegionsBothWays() {
        val extent = Rect(100f, 0f, 900f, 1600f)
        val map = ComicInspectGeometry.fit(extent.size, Size(200f, 300f))
        assertEquals(Size(150f, 300f), map)
        val mapped = ComicInspectGeometry.toMap(Rect(300f, 400f, 500f, 800f), extent, map)
        assertEquals(Rect(37.5f, 75f, 75f, 150f), mapped)
        val restored = ComicInspectGeometry.fromMap(Offset(75f, 150f), extent, map)
        assertEquals(500f, restored.x, 0.01f)
        assertEquals(800f, restored.y, 0.01f)
    }

    @Test
    fun contrastIsIdentityWhenOffAndPivotsAroundMidGrey() {
        val identity = ComicInspectGeometry.contrastMatrix(1f)
        assertEquals(1f, identity[0], 0f)
        assertEquals(0f, identity[4], 0f)
        val boosted = ComicInspectGeometry.contrastMatrix(1.6f)
        assertEquals(127.5f, boosted[0] * 127.5f + boosted[4], 0.001f)
        assertEquals(1f, boosted[18], 0f)
    }

    @Test
    fun compactPageBadgeCoversSinglesAndSpreads() {
        assertEquals("12/40", comicPageBadge(listOf(11), 40))
        assertEquals("12-13/40", comicPageBadge(listOf(12, 11), 40))
        assertEquals("Page", comicPageBadge(emptyList(), 40))
    }
}
