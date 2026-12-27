package com.frameguide

import android.content.Context
import androidx.room.Room
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class LibraryTest {
    private fun <T> StudioDatabase.use(block: (StudioDatabase) -> T) = try { block(this) } finally { close() }
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val name = "library-test.db"
    private fun open() = Room.databaseBuilder(context, StudioDatabase::class.java, name)
        .allowMainThreadQueries().build()
    private fun entry() = StudioDatabase.Entry().apply {
        title = "站姿"
        category = "全身"
        geometry = preset(false).encode()
        version = 1
        thumbnail = byteArrayOf(1,2,3)
    }
    @After fun cleanup() { context.deleteDatabase(name) }

    @Test fun reopenFavoriteDeleteAndClear() {
        val id = open().use { it.library().insert(entry()) }
        open().use { db ->
            val dao = db.library()
            val other = dao.insert(entry())
            dao.toggle(id)
            val saved = dao.list().first()
            assertTrue(saved.favorite)
            assertNull(saved.thumbnail)
            assertEquals(preset(false), Template.decode(saved.version, saved.geometry))
            assertArrayEquals(byteArrayOf(1,2,3),dao.load(id).thumbnail)
            dao.remove(id)
            assertNull(dao.load(id))
            assertNotNull(dao.load(other))
            dao.clear()
            assertNull(dao.load(other))
        }
    }

    @Test fun failedWriteDoesNotDamageExistingRows() {
        open().use { db ->
            val dao = db.library()
            val id = dao.insert(entry())
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER fail_insert BEFORE INSERT ON templates BEGIN SELECT RAISE(ABORT, 'write failure'); END")
            assertThrows(Exception::class.java) { dao.insert(entry()) }
            assertEquals(id, dao.list().single().id)
        }
    }

    @Test fun absentMigrationFailsWithoutDestructiveReset() {
        open().use { db ->
            db.library().insert(entry())
            db.openHelper.writableDatabase.version = 2
        }
        open().use { db ->
            assertThrows(IllegalStateException::class.java) { db.library().list() }
        }
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { raw ->
            raw.rawQuery("SELECT title FROM templates", null).use {
                assertTrue(it.moveToFirst())
                assertEquals("站姿",it.getString(0))
            }
        }
    }
}
