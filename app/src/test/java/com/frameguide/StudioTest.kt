package com.frameguide

import org.junit.Assert.*
import org.junit.Test

class StudioTest {
    private val pose = preset(false).joints

    @Test fun templateRoundTripWithoutPhoto() {
        val t = preset(false).copy(outline = pose.take(5), place = Placement(.1f,-.2f,1.1f,true,.48f))
        assertEquals(t, Template.decode(1, t.encode()))
        assertFalse(t.encode().contains("uri"))
        assertFalse(t.encode().contains("bitmap"))
    }
    @Test fun invalidTemplatesRejected() {
        assertThrows(IllegalArgumentException::class.java) { Template(1, 1, pose.take(5)) }
        assertThrows(IllegalArgumentException::class.java) { Template.decode(2, preset(false).encode()) }
        assertThrows(IllegalArgumentException::class.java) { Template.decode(1, "{}") }
    }
    @Test fun importsDistinguishPeopleAndOcclusion() {
        assertTrue(quality(emptyList()).contains("未识别"))
        assertTrue(quality(listOf(pose,pose)).contains("多人"))
        assertTrue(quality(listOf(pose)).contains("单人"))
        assertTrue(quality(listOf(pose.map { it.copy(confidence = .1f) })).contains("低"))
        assertTrue(quality(listOf(pose.toMutableList().also { it[15] = Joint(.2f,.3f,0f) })).contains("遮挡"))
    }
    @Test fun mirroredFrontSwapsAnatomicalIndicesOnce() {
        val t = preset(false)
        val front = t.projectTo(200,300,true).first
        assertEquals(pose[16].x, front[15].x, .0001f)
        val both = t.copy(place = Placement(mirror = true)).projectTo(200,300,true)
        assertEquals(1 - pose[15].x, both.first[15].x, .0001f)
        assertEquals(pose[15].y, both.first[15].y, .0001f)
    }
    @Test fun outlineAndPoseShareTransform() {
        val t = preset(false).copy(outline = listOf(pose[11]), place = Placement(.18f,-.1f,1.15f))
        val (body, line) = t.projectTo(1920,1080,false)
        assertEquals(body[11], line.single())
    }
    @Test fun editsUndoAndClear() {
        val studio = Studio()
        studio.load(preset(false), null)
        studio.checkpoint()
        studio.edit { it.move(1f,-1f,10f) }
        assertEquals(Placement(.8f,-.8f,3f), studio.template?.place)
        studio.undo()
        assertEquals(Placement(), studio.template?.place)
        studio.load(null, null)
        assertFalse(studio.canUndo)
        assertNull(studio.template)
    }
    @Test fun positionPrecedesAction() {
        val translated = pose.map { it.copy(x=it.x+.12f) }
        val tip = coach(pose, translated, 1f, null)
        assertTrue(tip.text.contains("摄影师"))
        assertTrue(tip.text.contains("右"))
        assertTrue(tip.details.contains("动作 100"))
    }
    @Test fun scaleDoesNotChangeAction() {
        val small = pose.map { it.copy(x=it.x*.65f+.175f, y=it.y*.65f+.385f*.35f) }
        val tip = coach(pose, small, 1f, null)
        assertTrue(tip.text.contains("靠近"))
        assertTrue(tip.details.contains("动作 100"))
    }
    @Test fun handMovementAddressesModel() {
        val arm = pose.toMutableList().apply { set(15, get(15).copy(y=.28f)) }
        val tip = coach(pose,arm,1f,null)
        assertTrue(tip.text,tip.text.contains("模特") && tip.text.contains("左手腕") && tip.text.contains("下"))
        assertNotNull(tip.arrow)
    }
    @Test fun uncertainJointsAndMissingLevelDoNotInflateScore() {
        val hidden = pose.mapIndexed { i, p -> if (i in listOf(11,12,23,24)) p else p.copy(confidence=.1f) }
        assertNull(coach(pose, hidden, 1f, null).score)
        assertEquals(100, coach(pose, pose, 1f, null).score)
        assertFalse(coach(pose, pose, 1f, null).details.contains("水平"))
        assertFalse(coach(pose, pose, 1f, 12f).aligned)
    }
    @Test fun noGazeFallsBackToGrid() {
        assertTrue(composeTip(pose,Framing.SPACE,null).text.contains("网格"))
        assertTrue(composeTip(pose,Framing.CENTER,null).aligned)
        assertFalse(composeTip(pose,Framing.THIRD,null).aligned)
    }
    @Test fun hintWaitsAndClearsImmediately() {
        val filter = TipFilter()
        val ok = Tip("好",aligned=true)
        assertFalse(filter.update(ok,0).aligned)
        assertTrue(filter.update(ok,350).aligned)
        assertFalse(filter.update(Tip("遮挡"),351).aligned)
        assertFalse(filter.update(ok,352).aligned)
    }
    @Test fun countdownFiresOnceAtThreeAndFiveSeconds() {
        for (n in listOf(3,5)) {
            val timer = AutoShutter()
            assertFalse(timer.frame(pose,true,n,0))
            assertFalse(timer.frame(pose,true,n,800))
            assertEquals(n,timer.remaining)
            assertFalse(timer.frame(pose,true,n,799L+n*1000))
            assertTrue(timer.frame(pose,true,n,800L+n*1000))
            assertFalse(timer.frame(pose,true,n,801L+n*1000))
            assertNull(timer.remaining)
        }
    }
    @Test fun lossMovementAndManualCancelResetTimer() {
        val timer = AutoShutter()
        timer.frame(pose,true,3,0)
        timer.frame(pose,true,3,1000)
        timer.frame(emptyList(),true,3,1200)
        assertNull(timer.remaining)
        assertFalse(timer.frame(pose,true,3,3800))
        timer.frame(pose,true,3,4800)
        assertFalse(timer.frame(pose.map { it.copy(x=it.x+.1f) },true,3,7600))
        timer.cancel()
        assertFalse(timer.frame(pose,false,3,12000))
        assertFalse(timer.frame(pose,true,0,16000))
    }
    @Test fun leavingForegroundDisarms() {
        val studio = Studio()
        studio.seconds = 5
        studio.ready = true
        studio.disconnect()
        assertEquals(0,studio.seconds)
        assertFalse(studio.ready)
    }
    @Test fun knownAngleAndFrameCoverage() {
        assertEquals(90.0,fov(2.0,1.0),1e-8)
        val g = Gear(width=36.0,height=24.0,focal=50.0,portrait=false)
        val equal = g.frame(g.horizontal,1.5)
        assertEquals(1.0,equal.width,1e-8)
        assertEquals(1.0,equal.height,1e-8)
        assertTrue(equal.covered)
        assertFalse(g.frame(10.0,1.5).covered)
        assertEquals(g.vertical,g.copy(portrait=true).horizontal,1e-8)
        assertEquals(.5,g.copy(crop=2.0).frame(g.horizontal,1.5).width,1e-8)
    }
    @Test fun depthAndHyperfocal() {
        val g = Gear(focal=50.0, aperture=8.0,coc=.025)
        assertNull(g.depth().near)
        val d = g.copy(distance=5.0).depth()
        assertEquals(12.55,d.hyperfocal,1e-6)
        assertTrue(d.near!! < 5 && d.far!! > 5)
        assertNull(g.copy(distance=13.0).depth().far)
    }
    @Test fun invalidOpticsRejected() {
        assertThrows(IllegalArgumentException::class.java) { Gear(crop=0.0) }
        assertThrows(IllegalArgumentException::class.java) { Gear(distance=.01) }
        assertThrows(IllegalArgumentException::class.java) { Gear(aperture=1.0) }
        assertThrows(IllegalArgumentException::class.java) { Gear().frame(Double.NaN,1.0) }
    }
    @Test fun motionChangesExposure() {
        assertTrue(Gear().exposure().contains("缺少"))
        assertTrue(Gear(ev=8.0,moving=true).exposure().contains("1/500"))
    }

    @Test fun lostFrameOrInterruptionDisarmsActiveCountdown() {
        for (leave in listOf(false, true)) {
            val s = Studio().apply {
                ready = true
                framing = Framing.CENTER
                seconds = 3
            }
            for (i in 0..15) s.updateAt(pose, 100L*i)
            assertEquals(3, s.countdown)
            if (leave) s.updateAt(emptyList(),1600) else s.updateAt(pose,2500)
            assertNull(s.countdown)
            assertEquals(0,s.seconds)
        }
    }
    @Test fun switchingModesAlwaysDisarms() {
        val s = Studio()
        s.seconds = 3
        s.select(Mode.SCENE)
        assertEquals(0,s.seconds)
    }
}
