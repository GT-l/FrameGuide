package com.frameguide

import androidx.compose.ui.unit.IntSize
import org.junit.Assert.*
import org.junit.Test

class SubjectGuideTest {
    private val person = preset(false).joints
    private fun camera() = Studio().apply { ready = true; viewport = IntSize(300,400) }

    @Test fun noFaceTinyPasserbyAndWeakOrPartialPoseStayQuiet() {
        for (pose in listOf(emptyList(),person.take(1),person.map { it.copy(confidence=.3f) },
            person.map { it.copy(x=.4f+it.x*.15f,y=.5f+it.y*.15f) })) {
            val s = camera()
            for (t in 0L..2000L step 100L) {
                s.updateAt(pose,t)
                assertEquals("",s.tip.text)
                assertNull(s.tip.arrow)
                assertFalse(s.canShootNow)
            }
            assertEquals(Subject.NON_PERSON,s.subject)
        }
    }

    @Test fun hysteresisRejectsFlickerAndClearsOnDeparture() {
        val s = camera()
        val marginal = person.map { it.copy(confidence=.68f) }
        for (i in 0L..10L) {
            s.updateAt(if (i%2==0L) person else marginal,i*100)
            assertFalse(s.portrait)
        }
        for (t in 1100L..2000L step 100L) s.updateAt(person,t)
        assertTrue(s.portrait)
        assertFalse(s.coach)
        assertNotNull(s.tip.arrow)
        s.updateAt(marginal,2100)
        assertTrue(s.portrait)
        s.updateAt(emptyList(),2200)
        assertTrue(s.coach)
        assertFalse(s.portrait)
        assertEquals("",s.tip.text)
        assertNull(s.tip.arrow)
        s.updateAt(person,2300)
        assertFalse(s.portrait)
    }

    @Test fun explicitChoicesAndReferenceOverrideAutomaticClassification() {
        val s = camera()
        s.chooseGuide(GuideChoice.PORTRAIT)
        assertFalse(s.coach)
        for (t in 0L..600L step 100L) s.updateAt(emptyList(),t)
        assertTrue(s.tip.text.contains("人脸"))
        for (choice in listOf(GuideChoice.SCENERY,GuideChoice.OFF)) {
            s.chooseGuide(choice)
            for (t in 0L..1000L step 100L) s.updateAt(person,t)
            assertEquals("",s.tip.text)
            assertFalse(s.canShootNow)
        }
        s.load(preset(false),null)
        for (t in 1100L..2400L step 100L) s.updateAt(s.mapped!!.first,t)
        assertEquals(Mode.POSE,s.mode)
        assertTrue(s.canShootNow)
        s.select(Mode.FRAME)
        assertTrue(s.free)
    }

    @Test fun rapidSubjectJumpsNeverProduceInstructions() {
        val s = camera()
        for (i in 0L..40L) {
            val dx = if (i%2L==0L) .19f else -.19f
            s.updateAt(person.map { it.copy(x=it.x+dx) },i*50)
            assertFalse(s.portrait)
            assertEquals("",s.tip.text)
        }
    }

    @Test fun switchingToSceneryAndReferenceClearsOldPersonBeforeNextFrame() {
        val s = camera()
        for (t in 0L..1200L step 100L) s.updateAt(person,t)
        assertTrue(s.portrait)
        s.chooseGuide(GuideChoice.SCENERY)
        assertTrue(s.current.isEmpty())
        assertFalse(s.needsPose)
        s.updateAt(person,1300)
        assertTrue(s.current.isEmpty())
        s.load(preset(false),null)
        assertTrue(s.current.isEmpty())
        assertFalse(s.coach)
    }

    @Test fun sceneryFoodAndProDoNotReplaceExplicitPhotoPreference() {
        for (choice in listOf(GuideChoice.OFF,GuideChoice.PORTRAIT,GuideChoice.AUTO)) {
            val s = camera()
            s.chooseGuide(choice)
            repeat(12) {
                s.chooseGuide(GuideChoice.SCENERY)
                s.food = true
                assertTrue(s.coach)
                assertFalse(s.portrait)
                s.select(Mode.FRAME)
                s.professional = true
                assertFalse(s.coach || s.needsPose || s.food)
                s.returnToPhoto()
                assertEquals(choice,s.guide)
                assertFalse(s.food || s.professional)
            }
        }
    }
}
