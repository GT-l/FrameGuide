package com.frameguide

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class Candidate310Test {
    @get:Rule val dir = TemporaryFolder()

    @Test fun trackBoundariesExposeShiftAndDrift() {
        val video = TrackSpan(0,1200000000L)
        assertEquals("",trackWarning(video,TrackSpan(21000,1200000000L)))
        assertTrue(trackWarning(video,TrackSpan(350000,1200000000L)).contains("异常"))
        assertTrue(trackWarning(video,TrackSpan(0,1199000000L)).contains("异常"))
        assertTrue(trackWarning(video,null).contains("未知"))
    }

    @Test fun captureReportSeparatesMissingFromDifferent() {
        val manual = SensorValues(400,10000000,1f,1.8f,3)
        val auto = Reading(SensorValues(100,10000000),ae=1)
        assertEquals(listOf("ISO","AE"),auto.differences(manual))
        assertTrue(Reading(SensorValues()).differences(manual).isEmpty())
        val report = CaptureReport(Reading(manual),auto,null,Reading(manual.copy(iso=120)),
            SensorLimits(),RigLimits(),1f,false)
        assertEquals("ISO",report.warning())
        assertTrue(report.csv().contains("jpeg_exif,120,10000000"))
    }

    @Test fun repeatedStrongSpecificEvidenceRequired() {
        val votes = FoodEvidence()
        assertFalse(votes.record("cheeseburger",.922f,.012f,0))
        assertTrue(votes.record("cheeseburger",.922f,.012f,1250))
        assertFalse(votes.record("suit",.95f,.01f,2500))
        assertFalse(votes.record("pizza",.9f,.01f,3750))
        assertFalse(votes.record("pizza",.9f,.01f,8000))
        assertFalse(votes.record("pizza",.6f,.3f,9300))
    }

    @Test fun separatesOpticalFromPossibleCrop() {
        val q = SceneRequest(FrameGeometry(),Framing.GOLDEN,false,false,1f,3f,baseMm=24f,logicalId="0")
        assertTrue(q.longer(2f)!!.contains("可能数码"))
        assertTrue(q.copy(lenses=listOf(LensOption("P:0:2","",50f))).longer(2f)!!.contains("50mm 物理"))
        assertNull(q.copy(maxZoom=1f).longer(2f))
        assertNull(q.copy(minZoom=2.5f).longer(2f))
        assertNull(q.copy(zoom=2f).longer(2f))
        assertTrue(q.copy(lenses=listOf(LensOption("P:1:2","",50f))).longer(2f)!!.contains("可能数码"))
    }

    @Test fun exactHighOrderToneSurvivesRecoveryAndOldSettings() {
        val lut = sampleCube(65).byteInputStream().use(CubeLut::parse)
        for (i in lut.data.indices step 4) {
            lut.data[i] = if (i/4%65 == 3) 1f else 0f
            lut.data[i+1] = 0f
            lut.data[i+2] = 0f
        }
        val tone = Develop(brightness=.25f)
        val values = intArrayOf(0xff0b5dc5.toInt())
        ExportColors(lut,1f,tone).map(values,1)
        assertEquals(0xffd21010.toInt(),values.single())
        val source = dir.newFile("test.jpg").apply { writeText("private") }
        val shot = Shot(FrameGeometry(), PhotoOutput.CROP, Grade(lut,1f,tone))
        assertTrue(PendingPhotos.keep(dir.root,source,shot))
        val held = PendingPhotos.list(dir.root).single()
        assertEquals(tone,PendingPhotos.read(held).grade!!.tone)
        java.io.RandomAccessFile(held.path+".settings","rw").use { it.setLength(it.length()-28) }
        assertEquals(neutralTone,PendingPhotos.read(held).grade!!.tone)
    }
}
