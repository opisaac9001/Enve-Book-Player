package com.enve.hearth.shell

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HearthShelfPaneTest {
    @Test
    fun phonesKeepTheNarrowShelfInEitherOrientation() {
        assertNull(HearthShelfPane.shelfWidth(412.dp, 915.dp))
        assertNull(HearthShelfPane.shelfWidth(915.dp, 412.dp))
    }

    @Test
    fun portraitTabletsAndUnfoldedFoldablesKeepTheNarrowShelf() {
        assertNull(HearthShelfPane.shelfWidth(800.dp, 1280.dp))
        assertNull(HearthShelfPane.shelfWidth(841.dp, 900.dp))
        assertNull(HearthShelfPane.shelfWidth(1000.dp, 1000.dp))
    }

    @Test
    fun landscapeTabletsSplitIntoShelfAndPane() {
        assertEquals(432f, HearthShelfPane.shelfWidth(960.dp, 600.dp)!!.value, 0.01f)
        assertEquals(560.dp, HearthShelfPane.shelfWidth(1280.dp, 800.dp))
        assertEquals(560.dp, HearthShelfPane.shelfWidth(2560.dp, 1600.dp))
    }
}
