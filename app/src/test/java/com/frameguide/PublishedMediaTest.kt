package com.frameguide

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore.Images.Media
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PublishedMediaTest {
    class Store : ContentProvider() {
        private val root get() = RuntimeEnvironment.getApplication().cacheDir
        val pending = mutableSetOf<Uri>()
        val done = mutableListOf<Uri>()
        var failed = false
        override fun onCreate() = true
        override fun getType(uri: Uri) = "image/jpeg"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                           args: Array<out String>?, order: String?): Cursor? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            assertEquals(1, values!!.getAsInteger(Media.IS_PENDING))
            return Uri.withAppendedPath(uri,values.getAsString(Media.DISPLAY_NAME)).also { pending.add(it) }
        }
        override fun openFile(uri: Uri, mode: String) =
            ParcelFileDescriptor.open(File(root,uri.lastPathSegment!!),ParcelFileDescriptor.parseMode("wt"))
        override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<out String>?): Int {
            if (failed) return 0
            assertEquals(0,values!!.getAsInteger(Media.IS_PENDING))
            check(pending.remove(uri))
            done.add(uri)
            return 1
        }
        override fun delete(uri: Uri, where: String?, args: Array<out String>?): Int {
            pending.remove(uri)
            File(root,uri.lastPathSegment!!).delete()
            return 1
        }
    }

    @Test fun consecutiveSavesPublishOnlyCommittedUrisAndRollbackFailedWrite() {
        val root = RuntimeEnvironment.getApplication().cacheDir
        val store = org.robolectric.Robolectric.buildContentProvider(Store::class.java).create("media").get()
        val resolver = RuntimeEnvironment.getApplication().contentResolver
        val photo = File(root,"still.jpg").apply { writeText("still") }
        val motion = File(root,"motion.jpg").apply { writeText("motion") }
        val shot = Shot(FrameGeometry(),PhotoOutput.ORIGINAL)
        val reviews = mutableListOf<Uri>()
        repeat(6) { i ->
            store.failed = i == 2
            val live = i % 2 == 1
            val result = runCatching {
                publishPhoto(resolver,photo,shot,if (live) motion else null,i.toLong()) { uri ->
                    assertTrue(store.pending.isEmpty())
                    reviews.add(uri)
                }
            }
            assertTrue(store.pending.isEmpty())
            assertEquals(!store.failed, result.isSuccess)
            assertEquals(store.done,reviews)
            if (!store.failed) {
                val name = reviews.last().lastPathSegment!!
                assertEquals(live,name.endsWith("MP.jpg"))
                assertEquals(if (live) "motion" else "still", File(root,name).readText())
            }
        }
        assertEquals(5, reviews.distinct().size)
    }
}
