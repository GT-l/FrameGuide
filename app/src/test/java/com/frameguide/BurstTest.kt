package com.frameguide

import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class BurstTest {
    private val shot = Shot(FrameGeometry(),PhotoOutput.CROP)

    @Test fun boundedBurstSurvivesSlowWritersAndOutOfOrderCameraEvents() {
        repeat(100) { seed ->
            val random = kotlin.random.Random(seed)
            val run = Burst(shot)
            val journal = CaptureJournal()
            val session = Any()
            val pending = ArrayDeque<Long>()
            var current: Long? = null
            val records = mutableSetOf<Long>()
            var requests = 0
            fun advance() = run.advance(true,journal,session) {
                assertNull(current)
                current = checkNotNull(journal.beginPhoto(session))
                requests++
                true
            }
            assertFalse(advance())
            do {
                assertNull(journal.begin())
                assertNull(journal.beginPhoto(Any()))
                assertTrue(pending.size + (if (current == null) 0 else 1) in 1..2)
                if (current != null && (pending.isEmpty() || random.nextBoolean())) {
                    val id = checkNotNull(current)
                    journal.enqueue(id)
                    journal.enqueue(id)
                    pending.add(id)
                    current = null
                    run.jpeg()
                } else {
                    val id = pending.removeFirst()
                    assertTrue(records.add(id))
                    journal.finish(id)
                    run.settled(true)
                }
                assertEquals(pending.size,journal.waiting)
                assertEquals(current != null,journal.exposing)
            } while (!advance())
            assertEquals(30,requests)
            assertEquals(requests,run.saved)
            assertEquals(requests,records.size)
            assertFalse(journal.busy)
        }
    }

    @Test fun releaseFailureAndLossOfReadinessDrainWithoutAnotherRequest() {
        repeat(3) { reason ->
            val run = Burst(shot)
            val journal = CaptureJournal()
            val id = checkNotNull(journal.beginPhoto(this))
            if (reason == 0) run.stop()
            journal.enqueue(id)
            run.jpeg()
            if (reason == 1) run.settled(false)
            assertFalse(run.advance(reason != 2,journal,this) { error("extra exposure") })
            journal.finish(id)
            if (reason != 1) run.settled(true)
            assertTrue(run.advance(true,journal,this) { error("restarted") })
            assertEquals(if (reason == 1) 0 else 1,run.saved)
        }
        assertTrue(Burst(shot).advance(true,CaptureJournal(),this) { false })
    }

    @Test fun slotClockIncludesBackpressureAndNeverInventsAPublication() {
        val journal = CaptureJournal()
        var now = 10L
        val first = CaptureTiming(false,false) { now }
        first.feedback()
        val a = checkNotNull(journal.beginPhoto(this))
        now += 20
        first.jpeg()
        journal.enqueue(a,first)
        assertTrue(first.details().endsWith(",0,20"))
        val b = checkNotNull(journal.beginPhoto(this))
        val next = CaptureTiming(false,true) { now }
        now += 15
        next.jpeg()
        journal.enqueue(b,next)
        assertNull(journal.beginPhoto(this))
        assertTrue(next.details().endsWith(","))
        now += 100
        journal.finish(a)
        assertTrue(next.details().endsWith(",115"))
        assertFalse(next.success)
        journal.finish(b)
    }

    @Test fun orphanRequiresConsentAndActiveCaptureIsUntouched() {
        val dir = Files.createTempDirectory("interrupted").toFile()
        try {
            val active = StagedJpeg.next(dir).apply { writeText("writing") }
            val lost = File(dir,"inflight-previous-1.jpg").apply { writeBytes(byteArrayOf(-1,-40,0,-1,-39)) }
            val partial = File(dir,"inflight-previous-2.jpg").apply { writeText("broken") }
            repeat(2) { PendingPhotos.recoverInterrupted(dir) }
            assertTrue(active.isFile)
            assertFalse(partial.exists())
            assertFalse(lost.exists())
            val held = PendingPhotos.list(dir).single()
            assertFalse(PendingPhotos.hasSettings(held))
            assertTrue(MotionPhoto.isCompleteJpeg(held))
        } finally { dir.deleteRecursively() }
    }
}

class BurstUiTest : FinderFixture() {
    @Test fun holdSurvivesDisableAndReleasesWithoutAnExtraClick() = isolated { activity ->
        var enabled by mutableStateOf(true)
        var starts = 0
        var stops = 0
        var taps = 0
        activity.setContent {
            CaptureButton(enabled,"拍照",hold = {
                starts++
                enabled = false
                ({ stops++; enabled = true })
            }) { taps++ }
        }
        val key = button("拍照")
        key.performTouchInput { click() }
        key.performTouchInput { longClick() }
        ui.waitForIdle()
        assertEquals(1,starts)
        assertEquals(1,stops)
        assertEquals(1,taps)
        key.performTouchInput { down(center) }
        ui.mainClock.advanceTimeBy(900)
        key.performTouchInput { cancel() }
        ui.waitForIdle()
        assertEquals(2,starts)
        assertEquals(2,stops)
        enabled = false
        ui.waitForIdle()
        key.performTouchInput { longClick() }
        assertEquals(2,starts)
        assertEquals(1,taps)
    }
}
