package com.frameguide

import android.content.Context
import android.graphics.Bitmap
import androidx.room.Room
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class RecipeTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val name = "recipes-test.db"
    private fun open() = Room.databaseBuilder(context, StudioDatabase::class.java,name)
        .addMigrations(StudioDatabase.MIGRATION_1_2).allowMainThreadQueries().build()
    private fun <T> inDb(block: (StudioDatabase) -> T): T {
        val db = open()
        return try { block(db) } finally { db.close() }
    }
    @After fun cleanup() { context.deleteDatabase(name) }

    private val sample get() = sampleRecipes.first().second
    private fun row(data: Recipe) = StudioDatabase.RecipeRow().apply {
        payload = data.encode()
        version = RECIPE_FORMAT
    }

    @Test fun upgradeFromExportedSchemaPreservesTemplatesAndThumbnail() {
        val path = "schemas/com.frameguide.StudioDatabase/1.json"
        val file = listOf(File(path),File("app/$path")).first { it.exists() }
        val schema = JSONObject(file.readText()).getJSONObject("database")
        val sql = schema.getJSONArray("entities").getJSONObject(0).getString("createSql")
        context.openOrCreateDatabase(name,Context.MODE_PRIVATE,null).use { old ->
            old.execSQL(sql.replace("\${TABLE_NAME}", "templates"))
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) old.execSQL(setup.getString(i))
            old.execSQL("INSERT INTO templates VALUES(7,'旧模板','坐姿',1,42,1,?,?)",
                arrayOf(preset(true).encode(),byteArrayOf(1,2,3)))
            old.version = 1
        }
        inDb { db ->
            val dao = db.library()
            val old = dao.load(7L)
            assertEquals("旧模板",old.title)
            assertTrue(old.favorite)
            assertArrayEquals(byteArrayOf(1,2,3),old.thumbnail)
            assertNull(dao.withoutPhoto(7L).thumbnail)
            assertEquals(2,db.openHelper.writableDatabase.version)
            storeRecipe(db,"沿用旧姿势",sample.copy(templateId=7L))
        }
        inDb { db ->
            val recipe = Recipe.decode(db.library().recipes().single())
            assertEquals(preset(true),resolveRecipe(recipe,db.library(),CubeLut::preset).template)
        }
    }

    @Test fun roundTripPlacementCustomFrameAndPrivacy() {
        val custom = FrameSettings(width=8f,height=3f,mask=FrameMask.LINE).select(PhotoRatio.CUSTOM).copy(offset=.22f)
        val original = sample.copy(frame=custom,place=Placement(.2f,-.1f,1.35f,true,.6f),
            gear=Gear("自定义",36.0,24.0,40.0),strength=.51f,tone=Develop(tint=.25f,contrast=-.3f))
        val record = row(original)
        assertEquals(original,Recipe.decode(record))
        assertEquals(PhotoOutput.ORIGINAL,original.frameFor(FrameSettings(output=PhotoOutput.ORIGINAL)).output)
        assertThrows(IllegalArgumentException::class.java) { original.copy(frame=custom.copy(output=PhotoOutput.BOTH)) }
        assertThrows(IllegalArgumentException::class.java) { original.copy(strength=1.01f) }
        assertThrows(IllegalArgumentException::class.java) { original.copy(layer=Layer.PHOTO) }
        record.version = 99
        assertThrows(IllegalArgumentException::class.java) { Recipe.decode(record) }
        record.version = RECIPE_FORMAT
        record.payload = "broken"
        assertTrue(runCatching { Recipe.decode(record) }.isFailure)
    }

    @Test fun saveImportAndRecipeTogetherAndRollbackOnError() = inDb { db ->
        val dao = db.library()
        val draft = sample.copy(templateId=null)
        val saved = storeRecipe(db,"初次保存",draft,preset(false))
        assertEquals(saved.templateId,dao.list().single().id)
        assertNull(dao.load(saved.templateId!!).thumbnail)
        val id = dao.recipes().single().id
        dao.favoriteRecipe(id)
        val updated = storeRecipe(db,"更新",saved.copy(strength=.23f),updateId=id)
        val record = dao.recipes().single()
        assertTrue(record.favorite)
        assertEquals(updated,Recipe.decode(record))
        assertThrows(IllegalStateException::class.java) {
            storeRecipe(db,"不能留下多余模板",draft,preset(true),updateId=999)
        }
        assertEquals(1,dao.list().size)
        assertEquals(updated,Recipe.decode(dao.recipes().single()))
        dao.deleteRecipe(id)
        assertTrue(dao.recipes().isEmpty())
        assertEquals(1,dao.list().size)
    }

    @Test fun simultaneousLossCanBeRepairedWithoutStaleData() = inDb { db ->
        val dao = db.library()
        val original = storeRecipe(db,"资源缺失",sample.copy(templateId=null,lutId="gone"),preset(false))
        dao.clear()
        val missing = assertThrows(MissingResource::class.java) { resolveRecipe(original,dao) { null } }
        assertTrue(missing.pose && missing.color)
        val record = dao.recipes().single()
        assertEquals(original,Recipe.decode(record))
        val replacement = original.replaceTemplate(SITTING).copy(lutId="mono")
        val fixed = resolveRecipe(replacement,dao,CubeLut::preset)
        assertNotNull(fixed.lut)
        assertEquals(preset(true),fixed.template)
        storeRecipe(db,"已修复",replacement,updateId=record.id)
        assertEquals(replacement,Recipe.decode(dao.recipes().single()))
        val manual = resolveRecipe(original.replaceTemplate(null).copy(lutId=null),dao) { null }
        assertNull(manual.template)
        assertNull(manual.lut)
        assertEquals(Mode.FRAME,manual.recipe.mode)
    }

    @Test fun photoOnlyTemplatesCannotCreateOrOverwriteRecipes() = inDb { db ->
        val dao = db.library()
        val photoOnly = Template(100,200,emptyList())
        val id = dao.insert(StudioDatabase.Entry().apply {
            title = "图片参考"
            geometry = photoOnly.encode()
            thumbnail = byteArrayOf(1,2,3)
        })
        val invalid = sample.copy(templateId = id)
        assertNull(dao.withoutPhoto(id).recipeTemplate())
        assertThrows(IllegalArgumentException::class.java) {
            storeRecipe(db,"未入库",sample.copy(templateId = null),photoOnly)
        }
        assertThrows(IllegalStateException::class.java) { storeRecipe(db,"已入库",invalid) }
        assertTrue(dao.recipes().isEmpty())
        storeRecipe(db,"原配方",sample)
        val originalId = dao.recipes().single().id
        assertThrows(IllegalStateException::class.java) {
            storeRecipe(db,"替换",invalid,updateId = originalId)
        }
        assertEquals(sample,Recipe.decode(dao.recipes().single()))
        val missing = assertThrows(MissingResource::class.java) {
            resolveRecipe(invalid,dao,CubeLut::preset)
        }
        assertTrue(missing.pose)
        assertArrayEquals(byteArrayOf(1,2,3),dao.load(id).thumbnail)
    }

    @Test fun handOrFaceGeometryCanBeReusedWithoutAnyPhoto() = inDb { db ->
        val paths = listOf(listOf(Joint(.3f,.2f), Joint(.4f,.2f)))
        for (details in listOf(ReferenceDetails(hands = paths), ReferenceDetails(face = paths))) {
            val template = Template(100,200,emptyList(),details = details)
            val saved = storeRecipe(db,"细节",sample.copy(templateId = null),template)
            val row = db.library().load(checkNotNull(saved.templateId))
            assertNull(row.thumbnail)
            assertEquals(template,row.recipeTemplate())
            assertEquals(template,resolveRecipe(saved,db.library(),CubeLut::preset).template)
        }
    }

    @Test fun deletingAnActiveTemplateClearsItsImageHistoryAndCountdown() {
        val image = Bitmap.createBitmap(2,2,Bitmap.Config.ARGB_8888)
        try {
            for (deleted in listOf(42L,null)) {
                val studio = Studio().apply {
                    load(preset(false),image,42L)
                    checkpoint()
                    edit { it.copy(mirror = true) }
                    menu = Menu.LIBRARY
                    seconds = 3
                    countdown = 2
                }
                studio.onTemplateDeleted(41L)
                assertSame(image,studio.photo)
                assertTrue(studio.canUndo)
                studio.onTemplateDeleted(deleted)
                assertNull(studio.templateId)
                assertNull(studio.photo)
                assertNull(studio.template)
                assertFalse(studio.canUndo)
                assertNull(studio.countdown)
                assertEquals(0,studio.seconds)
                assertEquals(Mode.FRAME,studio.mode)
                assertEquals(Menu.LIBRARY,studio.menu)
            }
        } finally { image.recycle() }
    }

    @Test fun clearingCustomTemplatesPreservesOtherModesBuiltInsAndUnsavedReferences() {
        val studio = Studio()
        val pose = preset(true)
        for (id in listOf(SITTING,null)) {
            studio.load(pose,null,id)
            studio.onTemplateDeleted(null)
            assertEquals(pose,studio.template)
            assertEquals(id,studio.templateId)
            assertEquals(Mode.POSE,studio.mode)
        }
        studio.load(pose,null,42L)
        studio.select(Mode.SCENE)
        studio.lock(true)
        studio.onTemplateDeleted(null)
        assertNull(studio.template)
        assertEquals(Mode.SCENE,studio.mode)
        assertTrue(studio.locked)
    }

    @Test fun missingZoomDefaultsToOneAndInvalidMultipliersAreRejected() {
        val record = row(sample.copy(zoomRatio = 3f))
        assertEquals(3f,Recipe.decode(record).zoomRatio)
        val json = JSONObject(record.payload)
        json.remove("zoomRatio")
        record.payload = json.toString()
        assertEquals(1f,Recipe.decode(record).zoomRatio)
        record.payload = json.put("zoomRatio",0).toString()
        assertTrue(runCatching { Recipe.decode(record) }.isFailure)
        assertTrue(runCatching { sample.copy(zoomRatio = Float.NaN) }.isFailure)
    }

    @Test fun applyingNeverArmsShutterOrResurrectsReferencePhotos() = runBlocking {
        val studio = Studio().apply { front = true; seconds = 5; lock(true) }
        val color = ColorState(context,this) {}
        inDb { db ->
            val data = sample.copy(zoomRatio=2.75f,place=Placement(.1f,0f,1.3f,true,.7f))
            resolveRecipe(data,db.library(),CubeLut::preset).applyTo(studio,color)
            assertEquals(Mode.POSE,studio.mode)
            assertEquals(data.place,studio.template!!.place)
            assertNull(studio.photo)
            assertTrue(studio.front)
            assertFalse(studio.locked)
            assertEquals(0,studio.seconds)
            assertEquals(data.lutId,color.selected)
            assertEquals(data.strength,color.grade!!.strength)
            val snapshot = Recipe.capture(studio,data.frame.copy(output=PhotoOutput.BOTH),data.gear,color)
            assertEquals(data,snapshot)
            val next = data.replaceTemplate(null).copy(lutId=null,framing=Framing.FREE)
            resolveRecipe(next,db.library()){null}.applyTo(studio,color)
            assertNull(studio.template)
            assertNull(studio.templateId)
            assertNull(color.selected)
            assertTrue(studio.free)
        }
    }

    @Test fun allSensorPresetsAreUsable() {
        assertEquals(8,SensorFormat.entries.size)
        for (sensor in SensorFormat.entries) {
            val gear = Gear(sensor.label,sensor.width,sensor.height,50.0,portrait=false)
            assertEquals(fov(sensor.width,50.0),gear.horizontal,.0001)
            assertEquals(gear.vertical,gear.copy(portrait=true).horizontal,.0001)
        }
    }
}
