package com.frameguide

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.util.UUID

@Serializable
internal data class LutEntry(
    val id: String, val name: String, val category: String, val size: Int,
    val colors: List<Int>, val favorite: Boolean = false
) {
    val builtIn get() = id in defaults
    companion object {
        val defaults = linkedMapOf("clear" to "清透", "film" to "胶片", "cinema" to "青橙", "mono" to "黑白",
            "peach" to "蜜桃", "dusk" to "日落", "glacier" to "冰蓝", "jade" to "青森",
            "milk" to "奶油", "amber" to "琥珀", "ink" to "银盐", "night" to "霓虹")
        // 统一的冷暖色、肤色与灰阶色卡。缩略图不需要访问用户照片。
        val chart = listOf(0x8bcee5,0xffd8ac,0xc78365,0x77432e,0x628558,0x1a4444,
                0xfdedf1,0xcfcfcf,0x9e9e9e,0x666666,0x404040,0x121212)
        fun make(id: String, name: String, category: String, lut: CubeLut): LutEntry {
            return LutEntry(id,name,category,lut.size, chart.map { lut.color(it or (255 shl 24),1f) })
        }
    }
}

internal class LutStore(context: Context) {
    private companion object {
        val nameLock = Any()
        // Only cache the tiny immutable swatches, never the LUTs or user edits.
        val swatches by lazy {
            LutEntry.defaults.map { (id, name) -> LutEntry.make(id,name,"内置",CubeLut.preset(id)) }
        }
    }
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("lut-library",Context.MODE_PRIVATE)
    private val folder = File(app.filesDir,"lut-library")
    private fun file(id: String): File {
        require(UUID.fromString(id).toString() == id)
        return File(folder,"$id.cube")
    }

    private fun storedEntries() = prefs.all.values.mapNotNull { raw ->
        runCatching { Json.decodeFromString<LutEntry>(raw as String) }.getOrNull()
    }

    fun list(): List<LutEntry> {
        val stored = storedEntries()
        val metadata = stored.associateBy { it.id }
        val builtins = swatches.map { metadata[it.id] ?: it }
        return builtins + stored.filterNot { it.builtIn }.sortedBy { it.name }
    }

    fun save(entry: LutEntry) {
        require(entry.name.isNotBlank() && entry.name.length <= 48 && entry.category.length in 1..20)
        check(prefs.edit().putString(entry.id,Json.encodeToString(entry)).commit())
    }

    @Synchronized fun remove(entry: LutEntry) {
        loaded.remove(entry.id)
        require(!entry.builtIn)
        val source = file(entry.id)
        check(!source.exists() || source.delete())
        check(prefs.edit().remove(entry.id).commit())
    }

    // Imported files are immutable and get fresh UUIDs. Keep no extra strong reference:
    // the visible thumbnail or active grade owns the table. Loading is always on IO.
    private val loaded = linkedMapOf<String,java.lang.ref.WeakReference<CubeLut>>()

    @Synchronized fun load(entry: LutEntry): CubeLut {
        val source = if (entry.builtIn) null else file(entry.id)
        if (source != null && !source.isFile) {
            loaded.remove(entry.id)
            throw java.io.FileNotFoundException()
        }
        loaded[entry.id]?.get()?.let { return it }
        val lut = source?.inputStream()?.use(CubeLut::parse) ?: CubeLut.preset(entry.id)
        loaded.entries.removeAll { it.value.get() == null }
        if (loaded.size >= 16) loaded.remove(loaded.keys.first())
        loaded[entry.id] = java.lang.ref.WeakReference(lut)
        return lut
    }

    fun readUri(uri: Uri): Pair<LutEntry,CubeLut> {
        val resolver = app.contentResolver
        val name = runCatching {
            resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull()
        return checkNotNull(resolver.openInputStream(uri)).use { add(it,name ?: "导入色彩.cube") }
    }

    fun addMatch(lut: CubeLut): Pair<LutEntry,CubeLut> {
        val title = java.text.SimpleDateFormat("MM-dd HH:mm:ss",java.util.Locale.ROOT).format(java.util.Date())
        return addGenerated(lut,"参考 $title","参考配色")
    }

    fun addStyle(lut: CubeLut, requestedName: String, autoName: String): Pair<LutEntry,CubeLut> {
        val label = cleanName(requestedName).ifBlank { cleanName(autoName) }.ifBlank { "照片风格" }
        return addGenerated(lut,label,"照片提取")
    }

    private fun cleanName(value: String): String = value.filterNot {
        it.isISOControl() || it.category == CharCategory.FORMAT ||
            it.category == CharCategory.LINE_SEPARATOR || it.category == CharCategory.PARAGRAPH_SEPARATOR
    }.trim().take(48).trimEnd { it.isHighSurrogate() || it.isWhitespace() }

    private fun uniqueName(label: String): String {
        val existing = (LutEntry.defaults.values + storedEntries().map { it.name })
            .map { it.lowercase(java.util.Locale.ROOT) }.toSet()
        var title = label
        var next = 2
        while (title.lowercase(java.util.Locale.ROOT) in existing) {
            val suffix = " ($next)"
            title = label.take(48-suffix.length).trimEnd { it.isHighSurrogate() || it.isWhitespace() } + suffix
            next++
        }
        return title
    }

    private fun addGenerated(lut: CubeLut, name: String, category: String): Pair<LutEntry,CubeLut> {
        require(lut.size == 17)
        val text = buildString {
            appendLine("LUT_3D_SIZE 17")
            for (i in lut.data.indices step 4) {
                append(lut.data[i]).append(' ').append(lut.data[i+1]).append(' ').appendLine(lut.data[i+2])
            }
        }
        return text.byteInputStream().use { add(it,"$name.cube",category) }
    }

    fun add(input: InputStream, name: String, category: String = "导入"): Pair<LutEntry,CubeLut> {
        check(folder.isDirectory || folder.mkdirs())
        val id = UUID.randomUUID().toString()
        val dest = file(id)
        var saved = false
        try {
            dest.outputStream().buffered().use { out ->
                val bytes = ByteArray(16384)
                var count = 0
                while (true) {
                    val n = input.read(bytes)
                    if (n < 0) break
                    count += n
                    require(count <= CubeLut.LIMIT) { "文件不能超过 20 MiB" }
                    out.write(bytes,0,n)
                }
            }
            val cube = dest.inputStream().use(CubeLut::parse)
            val label = cleanName(cube.title.orEmpty()).ifBlank { cleanName(name.substringBeforeLast('.')) }
                .ifBlank { "导入色彩" }
            val entry = synchronized(nameLock) {
                LutEntry.make(id,uniqueName(label),category,cube).also { save(it); saved = true }
            }
            return entry to cube
        } finally {
            if (!saved) dest.delete()
        }
    }
}

/** 只在本次打开相机期间应用上次选择的 LUT。已导入的文件与收藏保留在本机。 */
internal class ColorState(context: Context, private val scope: CoroutineScope, private val message: (String) -> Unit) {
    private val store = LutStore(context)
    val filters = FilterFrames()
    fun thumbnailLut(entry: LutEntry) = store.load(entry)
    private val resolver = context.applicationContext.contentResolver
    var target by mutableStateOf<ColorProfile?>(null)
        private set
    var choosingReference by mutableStateOf(false)
    var importing by mutableStateOf(false)
    var extractionProgress by mutableStateOf<Pair<Int,Int>?>(null)
        private set
    private var extractionJob: Job? = null

    fun cancelExtraction() {
        val progress = extractionProgress ?: return
        if (progress.first < progress.second) extractionJob?.cancel()
    }

    fun extractStyle(
        uris: List<Uri>, name: String,
        read: suspend (Uri) -> ColorProfile = { ColorProfile.read(resolver,it) }
    ) = launchTask("照片 LUT 提取失败") {
        val sources = uris.distinct()
        require(sources.size in 1..STYLE_PHOTO_LIMIT) { "请选择 1–$STYLE_PHOTO_LIMIT 张照片" }
        extractionJob = currentCoroutineContext().job
        extractionProgress = 0 to sources.size
        try {
            val profiles = mutableListOf<ColorProfile>()
            for ((index,uri) in sources.withIndex()) {
                currentCoroutineContext().ensureActive()
                val profile = try {
                    withContext(Dispatchers.IO) { read(uri) }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
                if (profile != null) profiles.add(profile)
                extractionProgress = (index+1) to sources.size
            }
            require(profiles.isNotEmpty()) { "没有有效照片，请换一组照片重试" }
            currentCoroutineContext().ensureActive()
            val (entry,lut) = withContext(Dispatchers.IO) {
                val profile = ColorProfile.average(profiles)
                store.addStyle(profile.styleLut(),name,profile.styleName())
            }
            refresh()
            selected = entry.id
            cube = lut
            strength = .75f
            comparing = false
            cancelMatch()
            importing = false
            managing = false
            opened = true
            message("已从 ${profiles.size} 张照片提取 ${entry.name}"
                + if (profiles.size < sources.size) "（跳过无效图）" else "")
        } finally {
            extractionJob = null
            extractionProgress = null
        }
    }
    fun cancelMatch() { target = null; choosingReference = false }
    fun reference(uri: Uri) = readReference { ColorProfile.read(resolver,uri) }
    fun reference(image: Bitmap) = readReference { ColorProfile.sample(image) }
    private fun readReference(read: () -> ColorProfile) = launchTask("读取参考色彩失败") {
        target = withContext(Dispatchers.IO) { read() }
        choosingReference = false
        opened = true
    }
    fun match(session: CameraSession, frame: FrameGeometry) = launchTask("配色失败") {
        val reference = target ?: return@launchTask
        val source = session.sampleColor(frame)
        val (entry,lut) = withContext(Dispatchers.IO) { store.addMatch(source.match(reference)) }
        refresh()
        selected = entry.id
        cube = lut
        strength = .75f
        comparing = false
        target = null
        message("配色已存入色彩库，可拖动调整强度")
    }
    var entries by mutableStateOf(emptyList<LutEntry>())
        private set
    var selected by mutableStateOf<String?>(null)
        private set
    private var cube by mutableStateOf<CubeLut?>(null)
    var strength by mutableFloatStateOf(1f)
    var comparing by mutableStateOf(false)
    var busy by mutableStateOf(false)
        private set
    var opened by mutableStateOf(false)
    var managing by mutableStateOf(false)
    var tone by mutableStateOf(Develop())
    val adjusted get() = tone != Develop()
    val input get() = DevelopInput(cube?.let { Grade(it,strength) },tone)
    private var rendered by mutableStateOf<Pair<DevelopInput,Grade?>?>(null)
    val developing get() = adjusted && rendered?.first != input
    val grade get() = if (adjusted) rendered?.second else input.source
    val preview get() = grade?.let { if (comparing) it.copy(strength = 0f) else it }
    val name get() = (entries.find { it.id == selected }?.name ?: "原色") + if (adjusted) " · 后期" else ""

    suspend fun process(request: DevelopInput) {
        if (request.tone == Develop()) { rendered = null; return }
        try {
            val result = withContext(Dispatchers.Default) { request.render() }
            if (input == request) rendered = request to result
        } catch (e: CancellationException) { throw e }
        catch (_: OutOfMemoryError) {
            tone = Develop()
            message("内存不足，已关闭后期调整")
        }
    }

    private fun launchTask(failure: String, task: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { task() }
            catch (e: CancellationException) { throw e }
            catch (_: OutOfMemoryError) { message("内存不足，请换用较小的文件") }
            catch (e: Exception) {
                val detail = if (e is IllegalArgumentException || e is IllegalStateException) e.message else null
                message(if (detail != null && detail.length <= 40) "$failure · $detail" else failure)
            } finally { busy = false }
        }
    }

    private suspend fun refresh() { entries = withContext(Dispatchers.IO) { store.list() } }
    // The recipe sheet owns its initial read. It can cancel without holding the editor lock.
    suspend fun ensureLibrary() {
        if (entries.isNotEmpty()) return
        val initial = withContext(Dispatchers.IO) { store.list() }
        if (entries.isEmpty()) entries = initial
    }
    fun initialize() = launchTask("色彩库读取失败") { refresh() }

    fun reset() { tone = Develop(); cube = null; selected = null; comparing = false }
    fun applyRecipe(value: ReadyRecipe) {
        tone = value.recipe.tone
        cube = value.lut
        selected = value.recipe.lutId
        strength = value.recipe.strength
        comparing = false
        opened = false
    }
    fun select(entry: LutEntry) = launchTask("色彩文件不可用，已恢复原色") {
        try {
            cube = withContext(Dispatchers.IO) { store.load(entry) }
            selected = entry.id
            comparing = false
        } catch (e: Exception) { reset(); throw e }
    }

    fun importFile(uri: Uri) = launchTask("导入失败，请选择有效的 3D .cube 文件") {
        val (entry, lut) = withContext(Dispatchers.IO) { store.readUri(uri) }
        refresh()
        selected = entry.id
        cube = lut
        strength = 1f
        comparing = false
        managing = false
        importing = false
        opened = true
        message("已应用 ${entry.name}")
    }

    fun update(entry: LutEntry) = launchTask("更新色彩信息失败") {
        withContext(Dispatchers.IO) { store.save(entry) }
        refresh()
    }

    fun remove(entry: LutEntry) = launchTask("删除色彩失败") {
        withContext(Dispatchers.IO) { store.remove(entry) }
        if (entry.id == selected) reset()
        refresh()
    }
}
