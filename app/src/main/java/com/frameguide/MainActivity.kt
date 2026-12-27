package com.frameguide

import android.Manifest.permission.CAMERA
import android.content.Intent
import android.content.res.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.camera.view.PreviewView
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.frameguide.core.update.UpdateInstaller
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private val reader by lazy { PoseReader(applicationContext) }
    private val worker = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private fun message(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun permitted() = checkSelfPermission(CAMERA) == PackageManager.PERMISSION_GRANTED

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme(colorScheme = darkColorScheme(primary = lime)) { Finder() } }
    }

    override fun onDestroy() {
        super.onDestroy()
        worker.executor.execute { reader.close() }
        worker.close()
    }

    @Composable private fun Finder() {
        val s = remember { Studio() }
        val view = remember { PreviewView(this).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
        val scope = rememberCoroutineScope()
        val color = remember { ColorState(applicationContext, scope, ::message) }
        LaunchedEffect(color) { color.initialize() }
        val pickLut = rememberLauncherForActivityResult(OpenDocument()) { uri ->
            if (uri != null) color.importFile(uri)
        }
        val pickColor = rememberLauncherForActivityResult(GetContent()) { uri ->
            if (uri != null) color.reference(uri)
        }
        fun importLut() { pickLut.launch(arrayOf("*/*")) }
        var allowed by remember { mutableStateOf(permitted()) }
        var settings by rememberSaveable { mutableStateOf(false) }
        val ask = rememberLauncherForActivityResult(RequestPermission()) {
            allowed = it
            settings = !it && !shouldShowRequestPermissionRationale(CAMERA)
        }
        var binding by remember { mutableStateOf<Any?>(null) }
        var video by remember { mutableStateOf(false) }
        val videoView = if (video) remember {
            PreviewView(this).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
        } else null
        val rotation = observeRotation(videoView ?: view, binding != null, s)
        SpeakCountdown(this, s, binding != null)
        val metrics = monitor(s, binding != null && !video && allowed)
        DisposableEffect(Unit) {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> {
                        allowed = permitted()
                        if (allowed) settings = false else video = false
                        binding = Any()
                    }
                    Lifecycle.Event.ON_PAUSE -> { binding = null; color.comparing = false; s.disconnect() }
                    else -> Unit
                }
            }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
        DisposableEffect(allowed, binding, s.viewport, s.front, rotation, color.selected != null, video) {
            s.error = ""
            if (!video && allowed && binding != null && s.viewport.width > 0 && s.viewport.height > 0) {
                s.session = CameraSession(this@MainActivity, view, worker.executor, reader, s.front,
                    initialGrade = color.preview, onPreviewFailure = {
                        color.reset()
                        message("此设备暂时无法预览调色，已恢复原色拍摄")
                    },
                    onSaving = { s.saving = it },
                    onAlignment = { s.scene = it }, onPose = s::update,
                    onTiming = { ms, shown -> s.stats?.analysis(ms, shown) },
                    onStatus = { ready, reason ->
                        s.ready = ready
                        s.error = reason
                        if (!ready || reason.isNotEmpty()) s.cancel()
                    }, message = ::message)
                s.session?.start()
            }
            onDispose { s.disconnect() }
        }

        val prefs = remember { getSharedPreferences("optics", MODE_PRIVATE) }
        var profiles by remember {
            mutableStateOf(runCatching {
                Json.decodeFromString<List<Gear>>(prefs.getString("gears", null)!!).ifEmpty { listOf(Gear()) }
            }.getOrDefault(listOf(Gear())))
        }
        val horizontal = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        var settingsFrame by remember {
            mutableStateOf(FrameSettings.restore(prefs.getString("frameSettings", null), prefs.getString("ratio", null)))
        }
        var quickFrame by remember { mutableStateOf(false) }
        var openCustom by remember { mutableStateOf(false) }
        val geometry = settingsFrame.geometry(horizontal)
        val output = settingsFrame.output
        BindGrade(color) { photo, preview ->
            s.configure(Shot(geometry, output, photo))
            preview?.let { s.session?.updatePreview(it) }
        }
        fun setFrame(value: FrameSettings) {
            settingsFrame = value
            prefs.edit().putString("frameSettings", Json.encodeToString(value)).apply()
        }
        var recipeGear by remember { mutableStateOf<Gear?>(null) }
        val gear = recipeGear ?: profiles.last()
        val camera = if (s.front) "前置" else "后置"
        val calibrationKey = "$camera-${(s.aspect*1000).roundToInt()}"
        var angle by remember(calibrationKey) { mutableStateOf(prefs.getString(calibrationKey, null)?.toDoubleOrNull()) }
        val frame = angle?.let { gear.frame(it, s.aspect.toDouble()) }
        val export = rememberLauncherForActivityResult(CreateDocument("text/csv")) { uri ->
            if (uri != null) {
                val data = s.samples.csv()
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            checkNotNull(contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(data) }
                        }
                        message("已导出性能记录")
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { message("导出失败，请检查存储位置") }
                }
            }
        }
        val about = remember { UpdateState(applicationContext) }
        val pickApk = rememberLauncherForActivityResult(OpenDocument()) { uri -> if (uri != null) about.installLocalApk(scope, uri) }
        LaunchedEffect(Unit) {
            withContext(Dispatchers.IO) {
                UpdateInstaller.cleanupDownloadedApks(applicationContext)
                val cutoff = System.currentTimeMillis() - 3600000
                cacheDir.listFiles()?.filter { (it.name.startsWith("shot-") || it.name.startsWith("crop-")) && it.extension == "jpg" &&
                    it.lastModified() < cutoff }?.forEach { it.delete() }
            }
        }
        val pick = rememberLauncherForActivityResult(GetContent()) { uri ->
            if (uri != null) scope.launch {
                s.loading = true
                try {
                    val ref = withContext(worker) { reader.importReference(uri) }
                    s.load(ref.template, ref.bitmap)
                    message(ref.notice)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { message("读取失败，请检查照片格式或重新选择") }
                finally { s.loading = false }
            }
        }
        fun closeColor() {
            color.opened = false
            if (!color.busy) color.cancelMatch()
        }
        fun open(menu: Menu) { closeColor(); quickFrame = false; s.cancel(); s.menu = menu }
        fun close() { openCustom = false; s.menu = null }
        BackHandler(color.opened) { closeColor() }
        BackHandler(quickFrame) { quickFrame = false }
        BackHandler(s.seconds != 0) { s.cancel() }

        if (videoView != null) {
            VideoFinder(this@MainActivity,videoView,binding,rotation,s.front,color.grade,color.name) { video = false }
            return
        }

        Column(Modifier.fillMaxSize().background(Color(0xff101114)).systemBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    Strip {
                        Mode.entries.forEach { mode ->
                            FilterChip(s.mode == mode, {
                                if (mode == Mode.POSE && s.template == null) open(Menu.LIBRARY)
                                else s.select(mode)
                            }, { Text(mode.label) }, enabled = !s.loading)
                        }
                    }
                }
                TextButton({ s.cancel(); closeColor(); quickFrame = !quickFrame }) { Text(if (quickFrame) "完成" else "画幅") }
                TextButton({ open(Menu.TOOLS) }) { Text("更多") }
            }
            if (metrics.isNotEmpty()) Text(metrics, style = MaterialTheme.typography.labelSmall)
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                val base = if (settingsFrame.ratio == PhotoRatio.FILL) null else PhotoRatio.STANDARD.aspect(horizontal)
                val size = base?.let { Modifier.aspectRatio(it) } ?: Modifier.fillMaxSize()
                Box(size.clipToBounds().background(Color.Black).onSizeChanged { s.viewport = it }) {
                    if (allowed) AndroidView({ view }, Modifier.fillMaxSize())
                    FrameShade(geometry, settingsFrame.mask)
                    Box(Modifier.insideFrame(geometry).clipToBounds()
                        .then(if (quickFrame) Modifier else Modifier.editGesture(s))) {
                        Overlay(s, frame)
                    }
                    if (quickFrame) PositionHandle(geometry) { setFrame(settingsFrame.copy(offset = it)) }
                }
                val label = when {
                    s.loading -> "正在提取姿势和轮廓…"
                    !allowed -> "可先导入参考照"
                    s.error.isNotEmpty() -> s.error
                    !s.ready -> "正在连接相机…"
                    s.mode == Mode.LENS -> when {
                        frame == null -> "请先标定当前手机镜头"
                        !frame.covered -> "目标超出取景范围，请换广角或后退"
                        else -> "${gear.name} · 已标定 ${angle?.pretty()}°"
                    }
                    s.mode == Mode.SCENE -> if (s.locked) s.scene?.label ?: "正在锁定无人背景…" else "固定机位，让人物离开画面"
                    else -> s.tip.text
                }
                if (quickFrame && s.ready && s.error.isEmpty()) {
                    val hint = if (s.box == s.viewport) "左右滑动下方比例" else "拖动画面调整位置"
                    Text("${settingsFrame.ratio.label} · $hint", Modifier.align(Alignment.TopCenter)
                        .background(Color.Black.copy(.8f)).padding(8.dp), color = Color.White)
                } else Guidance(s, label)
                val bottom = Modifier.align(Alignment.BottomCenter).padding(6.dp)
                if (!allowed) Button({
                    if (settings) {
                        val uri = Uri.fromParts("package", packageName, null)
                        runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)) }
                            .onFailure { message("请在系统设置中允许「照着拍」使用相机") }
                    } else ask.launch(CAMERA)
                }, bottom) { Text(if (settings) "前往设置授权" else "开启相机") }
                else if (s.error.isNotEmpty()) Button({ binding = Any() }, bottom) { Text("重试") }
                else if (s.seconds != 0) Button({ s.cancel() }, bottom) { Text("取消自动拍摄 · ${s.seconds} 秒") }
            }
            if (color.opened) {
                ColorBar(color,settingsFrame.output,::importLut,s)
            } else if (quickFrame) {
                RatioBar(settingsFrame, ::setFrame) { openCustom = true; open(Menu.TOOLS) }
            } else when (s.mode) {
                Mode.FRAME -> Strip {
                    Framing.entries.forEach { f ->
                        FilterChip(s.framing == f, { s.cancel(); s.framing = f; s.resetHint() }, { Text(f.label) })
                    }
                    if (!s.free) TextButton({ open(Menu.SELFIE) }) { Text("自拍") }
                }
                Mode.POSE -> EditBar(s)
                Mode.SCENE -> TextButton({ s.lock(!s.locked) }, enabled = s.ready && s.error.isEmpty()) {
                    Text(if (s.locked) "解除锁定" else "锁定无人背景")
                }
                Mode.LENS -> TextButton({ open(Menu.GEAR) }) { Text("器材与标定 · $camera") }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically) {
                TextButton({ open(Menu.IMPORT) }, Modifier.weight(1f), enabled = !s.loading) { Text("导入") }
                TextButton({ open(Menu.LIBRARY) }, Modifier.weight(1f), enabled = !s.loading) { Text("模板") }
                Button({ s.cancel(); s.session?.takePicture(s.shot) }, enabled = s.ready && !s.saving && !color.busy && !color.comparing,
                    modifier = Modifier.sizeIn(minWidth = 68.dp, minHeight = 68.dp),
                    shape = CircleShape, contentPadding = PaddingValues(8.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = if (s.canShootNow) lime else Color.White,
                        contentColor = Color.Black)) { Text(when { s.saving -> "保存中"; s.canShootNow -> "✓ 拍照"; else -> "拍照" }) }
                TextButton({
                    s.cancel()
                    quickFrame = false
                    if (color.opened) closeColor() else color.opened = true
                }, Modifier.weight(1f), contentPadding = PaddingValues(2.dp)) {
                    Text(if (color.opened) "完成" else if (color.selected != null) "色彩●" else "色彩")
                }
                TextButton({ s.disconnect(); s.front = !s.front }, Modifier.weight(1.2f)) { Text(if (s.front) "切后置" else "切前置") }
            }
        }
        if (color.choosingReference) Panel("参考照片配色", { color.choosingReference = false }) {
            Text("选一张有权使用的照片，再对准要拍的场景。匹配后只在本机保存色表，不保存参考照片。相似光线下效果更好。")
            Button({ color.choosingReference = false; pickColor.launch("image/*") }, enabled = !color.busy) {
                Text("选择配色照片")
            }
            s.photo?.let { image ->
                OutlinedButton({ color.reference(image) }, enabled = !color.busy) { Text("使用当前跟拍参考图") }
            }
        }
        if (color.managing) LutManager(color, ::importLut)
        when (s.menu) {
            Menu.IMPORT -> Panel("导入单人参考照", ::close) {
                Text("照片只在本机分析。默认仅在当前页面显示原图，主动保存模板时可选择附带小图。请选择关节清晰的单人照片。")
                Button({ close(); pick.launch("image/*") }) { Text("选择照片") }
            }
            Menu.SAVE -> s.template?.let {
                SavePanel(it, s.photo, ::close) { id -> s.templateId = id; close(); message("模板已保存") }
            }
            Menu.LIBRARY -> LibraryPanel(::close, { open(Menu.RECIPES) }, s::load)
            Menu.RECIPES -> RecipePanel(s, Recipe.capture(s,settingsFrame,gear,color),color,::close) { name, ready ->
                ready.applyTo(s,color)
                setFrame(ready.recipe.frameFor(settingsFrame))
                recipeGear = ready.recipe.gear
                message("已套用「$name」")
            }
            Menu.GEAR -> GearPanel(profiles, gear, angle, "$camera · 比例 ${s.aspect.toDouble().pretty()}", ::close) { list, chosen, degrees ->
                recipeGear = null
                profiles = list.filterNot { it == chosen } + chosen
                angle = degrees
                prefs.edit().putString("gears", Json.encodeToString(profiles)).putString(calibrationKey, angle?.toString()).apply()
                close()
            }
            Menu.SELFIE -> Panel("自动自拍", ::close) {
                Text("选好倒数时间，把脸、双肩和髋部放进框内。对齐并站稳后自动拍一张。")
                Strip {
                    for (n in listOf(3,5)) Button({
                        s.seconds = n
                        close()
                    }, enabled = s.ready && !s.saving && s.error.isBlank() && (s.mode == Mode.FRAME || !s.template?.joints.isNullOrEmpty())) {
                        Text("$n 秒")
                    }
                }
                Choice("语音倒数（需离线中文语音）", s.voice) { s.voice = it }
            }
            Menu.TOOLS -> Panel("照着拍 · 拍摄选项", ::close) {
                OutlinedButton({ open(Menu.RECIPES) }, Modifier.fillMaxWidth(),
                    enabled = !s.loading && !s.saving) { Text("摄影配方") }
                OutlinedButton({
                    close()
                    s.disconnect()
                    video = true
                },Modifier.fillMaxWidth(),enabled = allowed && !s.loading && !s.saving && !color.busy) {
                    Text("静音录像 · 16:9")
                }
                Text(if (!allowed) "请先开启相机再录像" else "沿用当前色彩，视频独立取景。录像时转屏或离开应用会结束录制。")
                FrameOptions(settingsFrame, s.viewport, horizontal, openCustom, ::setFrame)
                if (!s.free && (s.mode == Mode.FRAME || s.mode == Mode.POSE)) {
                    TextButton({ open(Menu.SELFIE) }) { Text("设置自动自拍") }
                }
                Choice("显示性能采样", s.diagnostics) { s.diagnostics = it }
                if (s.diagnostics || s.samples.count > 0) {
                    Text("仅记录最近 600 组性能数据，不包含照片或关节坐标。")
                    Strip {
                        TextButton({ export.launch("FrameGuide-performance.csv") }, enabled = s.samples.count > 0) {
                            Text("导出 CSV（${s.samples.count}）")
                        }
                        TextButton({ s.samples.clear() }) { Text("清空记录") }
                    }
                }
                Choice("水平参考线", s.showLevel) { s.showLevel = it }
                Choice("显示姿势分项", s.showScore) { s.showScore = it }
                if (s.mode == Mode.POSE) {
                    Text("微调模板")
                    Strip {
                        listOf("左移" to (-.02f to 0f), "右移" to (.02f to 0f),
                            "上移" to (0f to -.02f), "下移" to (0f to .02f)).forEach { (label, delta) ->
                            TextButton({
                                s.checkpoint()
                                s.edit { it.move(delta.first, delta.second, 1f) }
                                close()
                            }) { Text(label) }
                        }
                    }
                    Strip {
                        for (amount in listOf(.95f, 1.05f)) TextButton({
                            s.checkpoint()
                            s.edit { it.move(0f, 0f, amount) }
                            close()
                        }) { Text(if (amount > 1) "放大" else "缩小") }
                    }
                    TextButton({ open(Menu.SAVE) }, enabled = !s.template?.joints.isNullOrEmpty()) { Text("保存模板") }
                    TextButton({ s.load(null, null) }) { Text("移除当前参考") }
                }
                TextButton({ open(Menu.ABOUT) }) { Text("关于与更新") }
            }
            Menu.ABOUT -> AboutDialog(state = about, onCheck = { about.checkForUpdate(scope) },
                onBrowser = { about.openInBrowser() },
                onPickLocal = { pickApk.launch(arrayOf("application/vnd.android.package-archive","application/octet-stream")) },
                onDismiss = ::close)
            null -> Unit
        }
    }
}
