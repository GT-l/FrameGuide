package com.frameguide

import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaRecoveryTest {
    @get:Rule val directory = TemporaryFolder()

    @Test fun coldStartRemovesOnlyAbandonedCaptureFilesAndNeverOffersIncompleteCrops() {
        val root = directory.root
        val old = listOf("shot-1.jpg","crop-1.jpg","raw-1.dng","live-1.mp4","motion-1.jpg")
            .map { directory.newFile(it) }
        val current = directory.newFile("live-2.mp4")
        val other = directory.newFile("shot-1.txt")
        val pending = directory.newFolder("pending-photos")
        val original = File(pending,"shot-3.jpg").apply { writeText("saved") }
        val partial = File(pending,"crop-3.jpg").apply { writeText("partial") }
        val started = current.lastModified()
        (old + partial + other).forEach { assertTrue(it.setLastModified(started - 5000)) }
        assertEquals(listOf(original), PendingPhotos.list(root))
        cleanAbandonedCaptures(root, started)
        PendingPhotos.cleanAbandonedCrops(root, started)
        assertTrue((old + partial).none { it.exists() })
        assertTrue(listOf(original,current,other).all { it.exists() })
    }

    @Test fun encoderTimeoutAndLateFinalizeDoNotResettleThePhoto() {
        for (first in listOf(true,false)) {
            val pair = MotionPair()
            if (first) {
                assertNull(pair.video(false))
                assertNull(pair.video(true))
                assertEquals(MotionPair.Result.STILL,pair.photo(true))
            } else {
                assertNull(pair.photo(true))
                assertEquals(MotionPair.Result.STILL,pair.video(false))
                assertNull(pair.video(true))
            }
            assertNull(pair.photo(true))
            assertNull(pair.video(false))
        }
    }

    @Test fun motionFailureAlwaysReturnsToStaticPublisherAndRemovesPartialContainer() {
        for (failure in listOf(IOException(),OutOfMemoryError(),UnsatisfiedLinkError())) {
            val clip = directory.newFile()
            val calls = mutableListOf<LiveMedia?>()
            settleLive(clip,directory.root,{ true }, { dest ->
                dest.writeText("partial")
                throw failure
            }, { calls.add(it) })
            assertEquals(1,calls.size)
            assertNull(calls.single()!!.motion)
            assertEquals(listOf(clip),directory.root.listFiles()!!.toList())
            calls.single()!!.delete()
        }
    }

    @Test fun validationFailurePublishesExactlyOnceWithoutVideo() {
        val clip = directory.newFile()
        var calls = 0
        settleLive(clip,directory.root,{ throw OutOfMemoryError() },{ error("no builder") }) {
            assertNull(it)
            calls++
        }
        assertEquals(1,calls)
        assertFalse(clip.exists())
    }

    @Test fun modelSlotReusesHealthyInstancesDiscardsFailedOnesAndClosesOnce() {
        var created = 0
        var closed = 0
        val slot = ModelSlot { created++; AutoCloseable { closed++ } }
        slot.run { }
        slot.run { }
        assertEquals(1,created)
        assertThrows(UnsatisfiedLinkError::class.java) { slot.run { throw UnsatisfiedLinkError() } }
        assertEquals(1,closed)
        slot.run { }
        assertEquals(2,created)
        slot.close()
        slot.close()
        assertEquals(2,closed)
    }

    @Test fun unrelatedFatalErrorsAreNotSilenced() {
        assertThrows(AssertionError::class.java) { AssertionError().checkRecoverable() }
    }
}
