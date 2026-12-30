package com.frameguide

import android.content.Context
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class PhoneCalibrationTest {
    private fun settings() = RuntimeEnvironment.getApplication()
        .getSharedPreferences("optics-test",Context.MODE_PRIVATE)

    @Test fun migratesDefaultFirstAndNeverResurrectsClearedValues() {
        val prefs = settings()
        prefs.edit().putString("后置-750","65.00").putString("后置-2350","45")
            .putString("前置-1333","72").putString("前置-750","null").apply()
        prefs.migratePhoneCalibration()
        assertEquals(PhoneCalibration(65.0,false),prefs.phoneCalibration(false))
        assertEquals(PhoneCalibration(72.0,true),prefs.phoneCalibration(true))
        prefs.edit().setPhoneCalibration(false,null).apply()
        prefs.migratePhoneCalibration()
        assertNull(prefs.phoneCalibration(false))
        assertFalse(prefs.contains("phoneFov.back"))
        assertEquals(72.0,prefs.phoneCalibration(true)!!.degrees,0.0)
    }

    @Test fun rejectsInvalidLegacyValuesAndKeepsACustomMeasurement() {
        val prefs = settings()
        prefs.edit().putString("后置-1333","NaN").putString("后置-750","180")
            .putString("后置-563","58.25").putString("前置-750","null").apply()
        prefs.migratePhoneCalibration()
        assertEquals(PhoneCalibration(58.25,false),prefs.phoneCalibration(false))
        assertNull(prefs.phoneCalibration(true))
        prefs.edit().setPhoneCalibration(false,PhoneCalibration(49.5,true)).apply()
        prefs.migratePhoneCalibration()
        assertEquals(PhoneCalibration(49.5,true),prefs.phoneCalibration(false))
    }

    @Test fun cropAndRotationAdjustEffectiveWidthWithoutChangingMeasurement() {
        val lens = PhoneCalibration(65.0,false)
        val vertical = IntSize(1080,1440)
        val horizontal = IntSize(1440,1080)
        for (offset in listOf(0f,.5f,1f)) {
            val portrait = FrameGeometry(9f/16,offset).box(1080,1440)
            val scale = lens.widthScale(vertical,portrait,false)
            assertEquals(.75,scale,1e-8)
            assertTrue(lens.effectiveDegrees(scale)<65.0)
            val wide = FrameGeometry(2.35f,offset).box(1080,1440)
            assertEquals(1.0,lens.widthScale(vertical,wide,false),1e-8)
            val square = FrameGeometry(1f,offset).box(1440,1080)
            assertEquals(1.0,lens.widthScale(horizontal,square,true),1e-8)
        }
        val original = FrameGeometry().box(1440,1080)
        assertEquals(4.0/3,lens.widthScale(horizontal,original,true),1e-8)
        assertEquals(1.0,lens.copy(landscape=true).widthScale(horizontal,original,true),1e-8)
        assertEquals(.75,lens.widthScale(IntSize(810,1440),FrameGeometry().box(810,1440),false),1e-8)
        assertEquals(65.0,lens.degrees,0.0)
    }

    @Test fun veryNarrowFramesCanExceedCoverageWithoutCrashing() {
        val lens = PhoneCalibration(1.0,false)
        val scale = lens.widthScale(IntSize(1080,1440),FrameGeometry(.25f).box(1080,1440),false)
        assertTrue(lens.effectiveDegrees(scale)<1.0)
        assertFalse(Gear().frame(lens.degrees,.25,scale).covered)
        val gear = Gear()
        val full = gear.frame(65.0,.75)
        val cropped = gear.frame(65.0,.75*.75,.75)
        assertEquals(full.width/.75,cropped.width,1e-8)
        assertEquals(full.height,cropped.height,1e-8)
    }

    @Test fun physicalAndLogicalLensesDoNotShareDefaultMeasurements() {
        val prefs = settings()
        prefs.edit().setPhoneCalibration(false,PhoneCalibration(65.0,false))
            .setPhoneCalibration(false,PhoneCalibration(23.0,true),"P:0:3").apply()
        assertNull(prefs.phoneCalibration(true,"P:0:3"))
        assertNull(prefs.phoneCalibration(false,"L:0"))
        assertEquals(23.0,prefs.phoneCalibration(false,"P:0:3")!!.degrees,0.0)
        prefs.edit().setPhoneCalibration(false,null,"P:0:3").apply()
        assertEquals(65.0,prefs.phoneCalibration(false)!!.degrees,0.0)
    }
}
