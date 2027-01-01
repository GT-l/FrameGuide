package com.frameguide

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** Private recovery queue. A rename keeps the JPEG even when writing an additional copy would fail. */
internal object PendingPhotos {
    const val TTL = 24L * 60 * 60 * 1000
    val changes = MutableStateFlow(0)
    private fun directory(root: File) = File(root, "pending-photos")
    private fun settings(file: File) = File(file.parentFile, file.name + ".settings")
    private fun motionFile(file: File) = File(file.parentFile,file.name + ".motion")
    fun motion(file: File) = motionFile(file).takeIf { it.isFile && it.length() > 0 }
    private val active = mutableSetOf<File>()

    // Prefer a zero-copy rename even when almost full. Across volumes, expose only a finished copy.
    private fun transfer(source: File, dest: File): Boolean {
        if (!source.isFile || dest.exists()) return false
        if (source.renameTo(dest)) return true
        val part = File(dest.parentFile,dest.name + ".part")
        return try {
            val size = source.length()
            source.inputStream().use { input ->
                part.outputStream().use { out ->
                    check(input.copyTo(out,64 * 1024) == size)
                    out.fd.sync()
                }
            }
            check(part.length() == size && !dest.exists() && part.renameTo(dest))
            runCatching { source.delete() }
            true
        } catch (_: Exception) { false }
        finally { part.delete() }
    }

    @Synchronized fun keep(root: File, source: File, shot: Shot, motion: File? = null): Boolean {
        val dir = directory(root)
        dir.mkdirs()
        val file = File(dir, source.name)
        if (settings(file).exists() || motionFile(file).exists() || !transfer(source,file)) return false
        // Move the assembled container without a second copy. Failure still leaves the static original.
        if (motion != null) runCatching { transfer(motion,motionFile(file)) }
        // If storage is full the complete original still requires explicit consent to publish.
        val spec = settings(file)
        try {
            DataOutputStream(spec.outputStream().buffered()).use { out ->
                out.writeFloat(shot.geometry.aspect ?: 0f)
                out.writeFloat(shot.geometry.offset)
                out.writeUTF(shot.output.name)
                val grade = shot.grade
                out.writeBoolean(grade != null)
                if (grade != null) {
                    out.writeFloat(grade.strength)
                    out.writeInt(grade.lut.size)
                    grade.lut.min.forEach(out::writeFloat)
                    grade.lut.max.forEach(out::writeFloat)
                    grade.lut.data.forEach(out::writeFloat)
                    grade.tone.values().forEach(out::writeFloat)
                }
                shot.depth?.let { out.writeFloat(it.f); out.writeFloat(it.x); out.writeFloat(it.y) }
            }
        } catch (_: Exception) { spec.delete() }
        changes.update { it + 1 }
        return true
    }

    @Synchronized fun recoverInterrupted(root: File) {
        val dir = directory(root)
        root.listFiles().orEmpty().filter { it.name.startsWith("crop-inflight-") &&
            !it.name.startsWith(StagedJpeg.cropPrefix) && it.extension == "jpg" }.forEach { it.delete() }
        root.listFiles().orEmpty().filter { StagedJpeg.orphan(it) }.forEach { file ->
            if (!MotionPhoto.isCompleteJpeg(file)) file.delete()
            else {
                dir.mkdirs()
                // No durable edit settings after a crash. Recovery requires explicit original consent.
                if (transfer(file, File(dir,file.name))) changes.update { it + 1 }
            }
        }
    }

    fun hasSettings(file: File) = settings(file).isFile

    fun read(file: File): Shot = DataInputStream(settings(file).inputStream().buffered()).use { input ->
        val geometry = FrameGeometry(input.readFloat().takeUnless { it == 0f }, input.readFloat())
        val output = PhotoOutput.valueOf(input.readUTF())
        val grade = if (input.readBoolean()) {
            val strength = input.readFloat()
            val cube = CubeLut.restore(input)
            // 0.3.9 and earlier stored only the cube. Reject incomplete new settings.
            var tone = neutralTone
            if (input.available() > 0) repeat(7) { tone = tone.set(it,input.readFloat()) }
            Grade(cube, strength, tone)
        } else null
        val depth = if (input.available() == 0) null else SimulatedDepth(input.readFloat(),input.readFloat(),input.readFloat())
        require(input.read() == -1)
        Shot(geometry, output, grade, depth)
    }

    // A retry creates the crop alongside the saved original, never expose it as another pending shot.
    fun cleanAbandonedCrops(root: File, started: Long) {
        directory(root).listFiles()?.filter {
            it.name.startsWith("crop-") && it.extension == "jpg" && it.isFile && it.lastModified() < started
        }?.forEach { it.delete() }
    }

    @Synchronized fun list(root: File, now: Long = System.currentTimeMillis()): List<File> {
        val files = directory(root).listFiles().orEmpty()
        files.filter { it.isFile && it.extension == "part" }.forEach { it.delete() }
        files.filter { it.extension == "motion" || it.extension == "settings" }.forEach {
            if (it.isFile && !File(it.parentFile,it.nameWithoutExtension).exists()) it.delete()
        }
        return files.filter { it.isFile && it.extension == "jpg" && !it.name.startsWith("crop-") }.filter {
            val expired = now - it.lastModified() >= TTL
            if (expired && it !in active) runCatching { remove(it) }
            !expired
        }.sortedBy { it.lastModified() }
    }

    private fun remove(file: File) {
        check(!file.exists() || file.delete())
        settings(file).delete()
        motionFile(file).delete()
    }

    fun resolve(file: File, action: () -> Unit) {
        synchronized(this) {
            check(file.isFile && System.currentTimeMillis() - file.lastModified() < TTL && active.add(file))
        }
        try {
            action()
            synchronized(this) { remove(file) }
        } finally {
            synchronized(this) { active.remove(file) }
            changes.update { it + 1 }
        }
    }
}

internal fun cleanAbandonedCaptures(cache: File, started: Long) {
    val temporary = Regex("""(?:(?:shot|crop|motion)-.+[.]jpg|raw-.+[.]dng|live-.+[.]mp4)""")
    cache.listFiles()?.filter {
        temporary.matches(it.name) && it.isFile && it.lastModified() < started
    }?.forEach { it.delete() }
}


internal object StagedJpeg {
    private val prefix = "inflight-${java.util.UUID.randomUUID()}-"
    val cropPrefix = "crop-$prefix"
    private val sequence = java.util.concurrent.atomic.AtomicLong()
    fun next(root: File) = File(root, "$prefix${sequence.incrementAndGet()}.jpg")
    fun orphan(file: File) = file.isFile && file.name.startsWith("inflight-") &&
        file.extension == "jpg" && !file.name.startsWith(prefix)
}
