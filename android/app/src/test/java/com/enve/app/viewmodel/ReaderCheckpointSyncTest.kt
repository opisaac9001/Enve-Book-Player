package com.enve.app.viewmodel

import com.enve.core.reader.EpubBridgeCheckpoint
import com.enve.core.reader.ReaderEngineKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderCheckpointSyncTest {
    private val first = EpubBridgeCheckpoint(
        publicationSha256 = "test-publication",
        providerFileId = "34",
        revision = 7,
        writerEpoch = 2,
        observedAt = 100_000,
        sourceEngine = ReaderEngineKind.FOLIATE,
        href = "chapter.xhtml",
        epubCfi = "epubcfi(/6/8!/4,/272/1:78,/274/1:119)",
        totalProgression = 0.42249730587516554,
    )
    private val second = first.copy(
        observedAt = 120_000,
        epubCfi = "epubcfi(/6/8!/4/276,/1:0,/1:144)",
        totalProgression = 0.4226763489964478,
    )

    @Test
    fun differentNewerCfiWinsInsideFormerEchoWindow() {
        val remote = first.copy(observedAt = 157_617)
        assertEquals(remote, select(second, remote))
    }

    @Test
    fun differentNewerCfiWinsAtIdenticalPercentage() {
        val remote = first.copy(observedAt = 130_000, totalProgression = second.totalProgression)
        assertEquals(remote, select(second, remote))
    }

    @Test
    fun differentNewerCfiWinsOutsideFormerEchoWindow() {
        val remote = first.copy(observedAt = 209_632)
        assertEquals(remote, select(second, remote))
    }

    @Test
    fun matchingCfiPreservesLocalPortableAnchor() {
        val remote = first.copy(observedAt = 130_000, href = null, revision = 0)
        assertEquals(first.copy(observedAt = 130_000), select(first, remote))
    }

    @Test
    fun olderRemoteDoesNotReplaceNewerLocal() {
        assertEquals(second, select(second, first))
    }

    @Test
    fun preciseCheckpointWinsTimestampTie() {
        assertEquals(first, select(first.copy(epubCfi = null), first))
    }

    @Test
    fun noCandidatesHasNoCheckpoint() {
        assertNull(selectCheckpointCandidate(emptyList()))
    }

    private fun select(local: EpubBridgeCheckpoint, remote: EpubBridgeCheckpoint) =
        selectCheckpointCandidate(
            listOf(
                CheckpointCandidate(local, local.observedAt, local = true),
                CheckpointCandidate(remote, remote.observedAt),
            ),
        )
}
