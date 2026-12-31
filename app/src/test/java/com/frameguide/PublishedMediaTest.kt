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
            ParcelFileDescriptor.open(File(root,uri.lastPathSegment!!),ParcelFileDescriptor.parseMode(if (mode == "r") "r" else "wt"))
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

    @Test fun allWritesFailThenRecoveryKeepsMotionAndCommitsReviewOnlyAfterSuccess() {
        val app = RuntimeEnvironment.getApplication()
        val store = org.robolectric.Robolectric.buildContentProvider(Store::class.java).create("media").get()
        val photo = File.createTempFile("shot-",".jpg",app.cacheDir).apply { writeText("original") }
        val mp = File.createTempFile("motion-",".jpg",app.cacheDir).apply { writeText("embedded") }
        val clip = File.createTempFile("live-",".mp4",app.cacheDir)
        val journal = CaptureJournal()
        val shot = Shot(FrameGeometry(),PhotoOutput.ORIGINAL)
        store.failed = true
        val status = publishCapture(app,photo,shot,false,true,LiveMedia(mp,clip),false) {
            fail("failed output became reviewable")
        }
        assertTrue(status.contains("暂存"))
        assertTrue(store.pending.isEmpty())
        assertFalse(clip.exists())
        val held = PendingPhotos.list(app.noBackupFilesDir).single()
        val original = checkNotNull(PendingPhotos.motion(held))
        assertEquals("embedded",original.readText())
        assertEquals("original",held.readText())
        store.failed = false
        val id = journal.next()
        PendingPhotos.resolve(held) {
            publishPhoto(app.contentResolver,held,PendingPhotos.read(held),original) {
                journal.publish(id,Recent(it,false))
            }
        }
        assertTrue(store.pending.isEmpty())
        assertEquals(store.done.single(),journal.recent?.uri)
        assertTrue(journal.recent!!.uri.lastPathSegment!!.endsWith("MP.jpg"))
        assertFalse(original.exists())
        assertFalse(held.exists())
    }

    @Test fun stalePublicationTimeoutOrReviewCannotOverwriteNewerSuccess() {
        val store = RuntimeEnvironment.getApplication().getSharedPreferences("journal",0)
        val journal = CaptureJournal().apply { restore(store) }
        val old = Recent(Uri.parse("content://media/video/1"),true)
        val newer = Recent(Uri.parse("content://media/images/2"),false)
        val first = checkNotNull(journal.begin())
        repeat(100) { assertNull(journal.begin()) }
        journal.finish(first)
        val second = checkNotNull(journal.begin())
        journal.finish(first)
        assertTrue(journal.busy)
        journal.publish(second,newer)
        journal.publish(first,old)
        journal.forget(old)
        journal.finish(second)
        assertFalse(journal.busy)
        assertEquals(newer,journal.recent)
        assertEquals(newer,CaptureJournal().apply { restore(store) }.recent)
        journal.forget(newer)
        journal.publish(second,newer)
        assertNull(journal.recent)
    }
}
