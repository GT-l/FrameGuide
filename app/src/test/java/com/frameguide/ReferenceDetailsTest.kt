package com.frameguide

import org.junit.Assert.*
import org.junit.Test

class ReferenceDetailsTest {
    private fun pose(): MutableList<Joint> = MutableList(33) { Joint(0f, 0f, 0f) }.apply {
        this[0] = Joint(.50f, .20f)
        this[11] = Joint(.35f, .40f)
        this[12] = Joint(.65f, .40f)
        this[15] = Joint(.18f, .55f)
        this[16] = Joint(.82f, .55f)
        this[17] = Joint(.14f, .52f)
        this[19] = Joint(.13f, .50f)
        this[21] = Joint(.17f, .51f)
    }
    private fun hand(x: Float, y: Float) = List(21) { i -> Joint(x + i * .001f, y - i * .002f) }
    private fun face(x: Float, y: Float) = List(478) { Joint(x, y) }

    @Test fun readsOldTemplateAndPreservesOptionalDetails() {
        val old = Template.decode(1, """{"width":100,"height":200,"joints":[]}""")
        assertFalse(old.details.hasGeometry)
        val info = ReferenceDetails(
            hands = listOf(listOf(Joint(.2f, .3f), Joint(.3f, .4f))),
            face = listOf(listOf(Joint(.4f, .1f), Joint(.5f, .2f))),
            handCount = 1, faceMesh = true, actions = listOf(FaceAction.OPEN_MOUTH)
        )
        val updated = old.copy(details = info)
        assertEquals(updated, Template.decode(1, updated.encode()))
    }

    @Test fun detailedPathsUseSameTransformAsOutlineIncludingMirrorZoomAndClipping() {
        val p = listOf(Joint(.1f, .2f), Joint(.9f, .8f))
        val t = Template(100, 200, emptyList(), outline = p,
            details = ReferenceDetails(hands = listOf(p), face = listOf(p)))
        for (place in listOf(Placement(), Placement(mirror = true), Placement(dx = .8f, zoom = 2f),
            Placement(dy = -.15f, zoom = .8f, mirror = true))) {
            val edited = t.copy(place = place)
            val outline = edited.projectTo(420, 300, front = true).second
            val detail = edited.projectDetails(420, 300)
            assertEquals(outline, detail.hands.single())
            assertEquals(outline, detail.face.single())
        }
        val mirrored = t.copy(place = Placement(mirror = true)).projectDetails(100, 200)
        assertEquals(.9f, mirrored.hands.single().first().x, .00001f)
        val clipped = t.copy(place = Placement(dx = .8f)).projectDetails(100, 200)
        assertEquals(0f, clipped.hands.single().last().confidence, 0f)
    }

    @Test fun associatesDistinctHandsWithVisibleWristsRejectsBackgroundHands() {
        val left = hand(.18f, .55f)
        val right = hand(.82f, .55f)
        val unrelated = hand(.50f, .90f)
        val selected = DetailGeometry.selectHands(pose(), listOf(unrelated, right, left), 100, 100)
        assertEquals(2, selected.size)
        assertEquals(left, selected[15])
        assertEquals(right, selected[16])
        val one = DetailGeometry.selectHands(pose().apply { this[16] = Joint(.82f, .55f, .1f) },
            listOf(left, right), 100, 100)
        assertEquals(setOf(15), one.keys)
    }

    @Test fun selectsCorrectFaceAndConservativeFallback() {
        val faces = listOf(face(.85f, .10f), face(.50f, .20f))
        assertEquals(1, DetailGeometry.selectFace(pose(), faces, 100, 100))
        assertNull(DetailGeometry.selectFace(emptyList(), faces, 100, 100))
        assertEquals(0, DetailGeometry.selectFace(emptyList(), faces.take(1), 100, 100))
        assertNull(DetailGeometry.selectFace(pose(), faces.take(1), 100, 100))
    }

    @Test fun onlyVisiblePoseFeaturesUsedWhenDetailModelsFail() {
        val knownPose = pose()
        val info = DetailGeometry.reference(knownPose, emptyList(), emptyList(), emptyList(), 100, 100)
        assertFalse(info.faceMesh)
        assertEquals(0, info.handCount)
        assertTrue(info.actions.isEmpty())
        assertTrue(info.hands.isNotEmpty())
        assertTrue(info.hands.flatten().all { it.confidence >= .55f })
        assertTrue(info.hands.flatten().all { it in knownPose })
        assertFalse(DetailGeometry.reference(emptyList(), emptyList(), emptyList(), emptyList(), 100, 100).hasGeometry)
    }

    @Test fun realTopologyProducesFingerPathsFaceContoursAndOnlyStrongPhysicalActions() {
        val details = DetailGeometry.reference(pose(), listOf(hand(.18f, .55f), hand(.82f, .55f)),
            listOf(face(.50f, .20f)), listOf(mapOf("jawOpen" to .8f, "mouthSmileLeft" to .9f,
                "mouthSmileRight" to .1f, "eyeBlinkLeft" to .7f, "eyeBlinkRight" to .8f)), 100, 100)
        assertEquals(2, details.handCount)
        assertEquals(12, details.hands.size)
        assertTrue(details.faceMesh)
        assertEquals(9, details.face.size)
        assertEquals(listOf(FaceAction.OPEN_MOUTH, FaceAction.CLOSED_EYES), details.actions)
    }

    @Test fun optionalFutureFieldsDoNotInvalidateKnownGeometry() {
        val photo = """{"width":10,"height":20,"joints":[],"details":{"handCount":1,"future":[1,2]},"future":{"version":42}}"""
        assertEquals(1,Template.decode(1,photo).details.handCount)
        assertThrows(IllegalArgumentException::class.java) { Template.decode(2,photo) }
        assertThrows(IllegalArgumentException::class.java) { Template.decode(1,photo.replace("10","0")) }
    }
}
