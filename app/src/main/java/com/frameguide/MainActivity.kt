package com.frameguide
import androidx.compose.ui.platform.testTag

import android.Manifest.permission.CAMERA
import android.Manifest.permission.RECORD_AUDIO
import android.content.Intent
import android.content.res.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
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

class MainActivity : ComponentActivity() {
    private val captures by viewModels<CaptureJournal>()
    private val reader by lazy { PoseReader(applicationContext) }
    // Import uses its own CPU models and queue. It never waits for the live VIDEO detector's lock.
    private val importWorker = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val importer = lazy { PoseReader(applicationContext) }
    private var releaseImport: Job? = null
    private val worker = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private fun message(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun permitted(permission: String = CAMERA) =
        checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        getSharedPreferences("optics",MODE_PRIVATE).migratePhoneCalibration()
        captures.restore(getSharedPreferences("recentCapture",MODE_PRIVATE))
        setContent {
            var motion by remember { mutableStateOf(motionEnabled(this)) }
            DisposableEffect(Unit) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) motion = motionEnabled(this@MainActivity)
                }
                lifecycle.addObserver(observer)
                onDispose { lifecycle.removeObserver(observer) }
            }
            MaterialTheme(colorScheme = cameraColors, typography = cameraType) {
                CompositionLocalProvider(LocalContentColor provides Color.White,
                    LocalMotionEnabled provides motion) { Finder() }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        worker.executor.execute { reader.close() }
        worker.close()
        releaseImport?.cancel()
        importWorker.executor.execute { if (importer.isInitialized()) importer.value.close() }
        importWorker.close()
    }

    @Composable private fun Finder() {
        val guidePrefs = remember { getSharedPreferences("finderControls", MODE_PRIVATE) }
        val s = remember { Studio(::message,captures).apply {
            chooseGuide(GuideChoice.entries.firstOrNull { it.name == guidePrefs.getString("guide",null) } ?: GuideChoice.AUTO)
            framing = Framing.entries.firstOrNull { it.name == guidePrefs.getString("grid",null) } ?: Framing.THIRD
            showLevel = guidePrefs.getBoolean("level",true)
            showScore = guidePrefs.getBoolean("score",false)
        } }
        fun rememberGuide() {
            guidePrefs.edit().putString("guide",s.guide.name).putString("grid",s.framing.name).apply()
        }
        // 照片页与视频页各用一个取景视图。同一个视图不能同时挂在两个 AndroidViewHolder 下，
        // 切换页面时新节点先插入、旧节点后移除，会抛「child already has a parent」。
        val photoView = remember { PreviewView(this).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
        val videoView = remember { PreviewView(this).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
        val scope = rememberCoroutineScope()
        val color = remember { ColorState(applicationContext, scope, ::message) }
        val pickLut = rememberLauncherForActivityResult(OpenDocument()) { uri ->
            if (uri != null) color.importFile(uri)
        }
        var pendingStyleName by rememberSaveable { mutableStateOf("") }
        val pickStyle = rememberLauncherForActivityResult(StylePhotoPicker()) { uris ->
            if (uris.isNotEmpty()) color.extractStyle(uris,pendingStyleName)
        }
        val pickColor = rememberLauncherForActivityResult(PhotoPicker()) { uri ->
            if (uri != null) color.reference(uri)
        }
        fun chooseFile(block: () -> Unit) {
            try { block() }
            catch (_: android.content.ActivityNotFoundException) { message("找不到可用的文件或照片选择器") }
            catch (_: SecurityException) { message("无法访问所选文件，请更换来源后重试") }
        }
        fun importLut() { chooseFile { pickLut.launch(arrayOf("*/*")) } }
        fun extractLut(name: String) {
            pendingStyleName = name
            chooseFile { pickStyle.launch(Unit) }
        }
        var allowed by remember { mutableStateOf(permitted()) }
        var settings by rememberSaveable { mutableStateOf(false) }
        val ask = rememberLauncherForActivityResult(RequestPermission()) {
            allowed = it
            settings = !it && !shouldShowRequestPermissionRationale(CAMERA)
        }
        var binding by remember { mutableStateOf<Any?>(null) }
        var video by remember { mutableStateOf(false) }
        // Loading the style library used to mark the shutter busy on every cold start.
        val usesLibrary = color.opened
        LaunchedEffect(usesLibrary) {
            if (usesLibrary && color.entries.isEmpty()) color.initialize()
        }
        var clipSpec by remember { mutableStateOf(ClipSpec()) }
        var audioGranted by remember { mutableStateOf(permitted(RECORD_AUDIO)) }
        var microphoneBlocked by rememberSaveable { mutableStateOf(false) }
        val askAudio = rememberLauncherForActivityResult(RequestPermission()) { granted ->
            microphoneBlocked = !granted && !shouldShowRequestPermissionRationale(RECORD_AUDIO)
            audioGranted = granted
            // 授权后直接打开声音，省掉再点一次；拒绝时保持静音并说明原因。
            if (video || !granted) clipSpec = clipSpec.copy(audio = granted)
            if (!granted) message("未授予麦克风权限，实况和录像保持静音")
        }
        val prefs = remember { getSharedPreferences("optics", MODE_PRIVATE) }
        val rig = remember {
            CameraRig(message = ::message).apply {
                motionFormat = MotionFormat.restore(prefs.getString(MotionFormat.KEY, null))
            }
        }
        val recent = captures.recent
        var reviewing by remember { mutableStateOf(false) }
        fun reviewRecent() {
            val item = captures.recent ?: return
            val foreground = binding ?: return
            if (reviewing || captures.busy) return
            reviewing = true
            scope.launch {
                try {
                    val readable = withContext(Dispatchers.IO) {
                        try {
                            contentResolver.openAssetFileDescriptor(item.uri,"r")?.use { true } ?: false
                        } catch (_: java.io.FileNotFoundException) { false }
                        catch (_: SecurityException) { false }
                        catch (_: Exception) { null }
                    }
                    if (captures.recent != item || binding !== foreground || captures.busy) return@launch
                    when (readable) {
                        true -> reviewMedia(item.uri,item.video) { captures.forget(item) }
                        false -> {
                            captures.forget(item)
                            message("最近拍摄的文件已无法访问，请到系统相册查看")
                        }
                        null -> message("暂时无法读取，请稍后再试")
                    }
                } finally { reviewing = false }
            }
        }
        var livePhoto by remember { mutableStateOf(false) }
        fun requestLiveAudio() {
            if (audioGranted) return
            if (microphoneBlocked) message("实况保持静音，可在系统设置中允许麦克风")
            else askAudio.launch(RECORD_AUDIO)
        }
        var photoSpec by remember { mutableStateOf(PhotoSpec()) }
        val photoInfo = remember { PhotoInfo() }
        val captureLog = remember { CaptureLog() }
        val rotation = observeRotation(window.decorView, binding != null, s)
        var shutterEvent by remember { mutableLongStateOf(0L) }
        SpeakCountdown(this, s, binding != null)
        val metrics = monitor(s, binding != null && !video && allowed)
        DisposableEffect(Unit) {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> {
                        allowed = permitted()
                        audioGranted = permitted(RECORD_AUDIO)
                        if (!audioGranted) clipSpec = clipSpec.copy(audio = false)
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
        // Once the effect is bound, reset and compare travel through it at zero strength.
        // Never keep a failed renderer alive or rebind simply because a tray opened.
        val neutral by remember { lazy { Grade(CubeLut.preset("clear"),0f) } }
        var effectBound by remember(binding,s.front,video,photoSpec,livePhoto) { mutableStateOf(false) }
        val renderPhotoGrade = color.preview ?: if (effectBound) neutral else null
        SideEffect { if (renderPhotoGrade != null && !video) effectBound = true }
        DisposableEffect(allowed, binding, s.viewport, s.front, rotation, renderPhotoGrade != null, video, livePhoto, livePhoto && audioGranted, photoSpec) {
            s.error = ""
            if (!video && allowed && binding != null && s.viewport.width > 0 && s.viewport.height > 0) {
                s.session = CameraSession(this@MainActivity, photoView, worker.executor, reader, s.front, s.zoom, rig, livePhoto,
                    audioGranted, photoSpec, photoInfo, color.filters,
                    initialGrade = renderPhotoGrade, onPreviewFailure = {
                        effectBound = false
                        color.opened = false
                        color.reset()
                        message("此设备暂时无法预览调色，已恢复原色拍摄")
                    },
                    captures = captures,
                    onCaptureTiming = captureLog::record,
                    onShutter = { shutterEvent++ },
                    onAlignment = { s.scene = it }, onPose = s::update,
                    onTiming = { ms, shown, cost -> s.stats?.analysis(ms, shown, cost) },
                    onStatus = { ready, reason ->
                        s.ready = ready
                        s.error = reason
                        if (!ready || reason.isNotEmpty()) s.cancel()
                    }, message = ::message)
                s.session?.needsPose = s.needsPose
                s.session?.start()
            }
            onDispose { s.disconnect() }
        }

        SideEffect {
            s.session?.needsPose = s.needsPose
            s.session?.metering = s.professional
        }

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
        var gridTray by remember { mutableStateOf(false) }
        var compareDepth by remember { mutableStateOf(false) }
        var formats by remember { mutableStateOf(false) }
        var cameraTray by remember { mutableStateOf(false) }
        var openCustom by remember { mutableStateOf(false) }
        val geometry = settingsFrame.geometry(horizontal)
        LaunchedEffect(s.mode,s.scenery,s.professional,geometry,s.zoom.pending,quickFrame,color.opened) {
            if (rig.focusMark != null) rig.unlock()
        }
        val output = settingsFrame.output
        SideEffect {
            s.session?.landscape = if (s.coach && !s.zoom.pending)
                SceneRequest(geometry,s.framing,s.food,s.front,s.zoom.ratio,s.zoom.range?.max ?: 1f,
                    s.autoFood,photoInfo.limits.lenses.find { it.key == photoInfo.effective.lens }?.equivalent
                        ?: s.zoom.baseMm,photoInfo.limits.lenses,
                    photoInfo.logicalId,s.zoom.range?.min ?: 1f,s.scenery) else null
        }
        val depthReason = when {
            rig.pro.limits.variable() -> "使用物理光圈"
            s.front -> "模拟景深仅支持后摄"
            livePhoto || photoSpec.hdr || photoSpec.raw -> "模拟景深仅支持普通静态 JPG"
            output == PhotoOutput.ORIGINAL -> "仅原图 · 请先选择保存成片"
            else -> null
        }
        val depth = s.depth.takeIf { s.professional && depthReason==null }
        val depthRequest = depth?.takeUnless { compareDepth || color.comparing || s.zoom.pending }?.let {
            DepthRequest(it,geometry,color.preview,s.zoom.ratio)
        }
        LaunchedEffect(s.front,photoSpec.lens,s.professional,depthReason,geometry) {
            s.depth = null
            compareDepth = false
        }
        val depthFrame = s.session?.depthFrame?.takeIf { it.request == depthRequest }
        var depthFresh by remember(depthFrame) { mutableStateOf(depthFrame!=null) }
        LaunchedEffect(depthFrame) { if (depthFrame!=null) { delay(450); depthFresh=false } }
        DisposableEffect(s.professional) {
            val active = s.professional
            onDispose { if (active) rig.pro.reset() }
        }
        BindGrade(color) { photo, preview ->
            s.configure(Shot(geometry, output, photo, depth))
            s.session?.depthRequest = depthRequest
            (preview ?: renderPhotoGrade)?.let { s.session?.updatePreview(it) }
        }
        fun setFrame(value: FrameSettings) {
            settingsFrame = value
            prefs.edit().putString("frameSettings", Json.encodeToString(value)).apply()
        }
        var recipeGear by remember { mutableStateOf<Gear?>(null) }
        val gear = recipeGear ?: profiles.last()
        val camera = if (s.front) "前置" else "后置"
        val lensKey = photoInfo.effective.lens
        var calibration by remember(prefs,s.front,lensKey) { mutableStateOf(prefs.phoneCalibration(s.front,lensKey)) }
        val lens = calibration.takeIf { s.mode == Mode.LENS }
        val scale = if (lens != null && s.viewport.width > 0 && s.viewport.height > 0)
            lens.widthScale(s.viewport,s.crop,horizontal,s.zoom.ratio) else 1.0
        val frame = lens?.let { gear.frame(it.degrees, s.aspect.toDouble(), scale) }
        var exportKind by rememberSaveable { mutableStateOf("preview") }
        val export = rememberLauncherForActivityResult(CreateDocument("text/csv")) { uri ->
            if (uri != null) {
                val data = when (exportKind) {
                    "grade" -> GradeProbe.csv()
                    "capture" -> captureLog.csv()
                    "sensor" -> photoInfo.lastCapture?.csv().orEmpty()
                    else -> s.samples.csv()
                }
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
                // Activity 重建时保留本进程中仍在编码或写入的文件。
                val started = System.currentTimeMillis() -
                    (android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime())
                cleanAbandonedCaptures(cacheDir, started)
                PendingPhotos.recoverInterrupted(noBackupFilesDir)
                PendingPhotos.cleanAbandonedCrops(noBackupFilesDir, started)
            }
        }
        val pick = rememberLauncherForActivityResult(PhotoPicker()) { uri ->
            if (uri != null) scope.launch {
                if (s.loading) return@launch
                s.loading = true
                releaseImport?.cancel()
                try {
                    val ref = withContext(importWorker) { importer.value.importReference(uri) }
                    s.load(ref.template, ref.bitmap)
                    message(ref.notice)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { message("读取失败，请检查照片格式或重新选择") }
                catch (_: OutOfMemoryError) { message("内存不足，请选择较小的参考照") }
                catch (_: LinkageError) { message("此设备无法加载识别模型") }
                finally {
                    s.loading = false
                    releaseImport = scope.launch {
                        delay(30_000)
                        withContext(importWorker) { importer.value.releaseReferences() }
                    }
                }
            }
        }
        fun closeColor() {
            color.opened = false
            if (!color.busy) color.cancelMatch()
        }
        fun close() { openCustom = false; s.menu = null }
        fun finishTools() { closeColor(); quickFrame = false; cameraTray = false; formats = false; gridTray = false; close() }
        fun open(menu: Menu) { finishTools(); s.cancel(); s.menu = menu }
        fun importPose() {
            finishTools()
            s.cancel()
            try { pick.launch(Unit) }
            catch (_: android.content.ActivityNotFoundException) {
                message("无法打开相册，请从模板库选择参考姿势")
                open(Menu.LIBRARY)
            } catch (_: SecurityException) { message("相册不可用，已保留当前参考") }
        }
        val tray: Tray = when {
            color.opened -> ToolTray.COLOR
            quickFrame -> ToolTray.RATIO
            gridTray -> ToolTray.GRID
            formats && s.professional -> ToolTray.FORMAT
            cameraTray -> ToolTray.CAMERA
            s.menu == Menu.EDIT -> ToolTray.ADJUST
            else -> s.mode
        }
        val unlocked = !s.loading && !s.saving && !color.busy
        val pendingChange by PendingPhotos.changes.collectAsState()
        var pending by remember { mutableStateOf(emptyList<java.io.File>()) }
        LaunchedEffect(binding, pendingChange) {
            if (binding != null) {
                val files = withContext(Dispatchers.IO) { PendingPhotos.list(noBackupFilesDir) }
                val fresh = files.any { it !in pending }
                pending = files
                if (fresh && !video && s.menu == null) open(Menu.RECOVERY)
            }
        }
        LaunchedEffect(binding, pending) {
            val first = pending.firstOrNull() ?: return@LaunchedEffect
            if (binding != null) {
                val expires = withContext(Dispatchers.IO) { first.lastModified() + PendingPhotos.TTL }
                delay((expires - System.currentTimeMillis()).coerceAtLeast(1000L))
                pending = withContext(Dispatchers.IO) { PendingPhotos.list(noBackupFilesDir) }
            }
        }
        LaunchedEffect(s.menu, pending) {
            if (s.menu == Menu.RECOVERY && pending.isEmpty()) close()
        }
        BackHandler(!video && s.menu == null && tray is Mode && s.mode != Mode.FRAME) {
            s.select(Mode.FRAME)
        }
        BackHandler(!video && tray !is Mode) { finishTools() }
        fun leavePro() {
            finishTools()
            s.returnToPhoto()
        }
        BackHandler(s.professional && tray is Mode && s.menu==null) { leavePro() }
        BackHandler(s.seconds != 0) { s.cancel() }

        if (video) {
            VideoFinder(this@MainActivity,videoView,binding,rotation,s.front,color.preview,color.name,s.zoom,
                clipSpec,audioGranted,onSpec = { clipSpec = it },
                onFlip = { s.front = !s.front },
                onAudio = {
                    if (!microphoneBlocked) askAudio.launch(RECORD_AUDIO)
                    else {
                        message("请在权限设置中允许麦克风，返回后点录音按钮开启声音")
                        chooseFile { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package",packageName,null))) }
                    }
                },
                recent = recent, captures = captures, review = ::reviewRecent,
                filters = color.filters, colors = color, colorBar = { done -> VideoColorBar(color, s.zoom, done) }) { video = false }
            return
        }

        val screen = LocalConfiguration.current
        val wideDock = (if (horizontal) screen.screenHeightDp else screen.screenWidthDp) >= 350
        val gridButton: @Composable () -> Unit = {
            SymbolButton(Mark.GRID,"构图参考线",gridTray,enabled = unlocked) {
                val show = !gridTray
                finishTools()
                s.cancel()
                gridTray = show
            }
        }
        val filterButton: @Composable () -> Unit = {
            val previewOnly = output == PhotoOutput.ORIGINAL && (color.adjusted || color.selected != null && color.strength > 0f)
            Press(if (previewOnly) "滤镜仅预览" else "滤镜",
                enabled = unlocked, selected = color.opened || color.adjusted || color.selected != null, action = {
                    val show = !color.opened
                    finishTools()
                    s.cancel()
                    color.opened = show
                }) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Glyph(Mark.PALETTE,if (color.opened || color.adjusted || color.selected != null) gold else Color.White,20.dp)
                    if (previewOnly) Text("仅预览",fontSize = 11.sp,color = gold,maxLines = 1)
                }
            }
        }
        CameraLayout(horizontal,tools = {
            if (s.professional) {
                ProTools(rig,photoInfo.effective,unlocked,formats || cameraTray,{
                    val show = !formats && !cameraTray
                    finishTools()
                    formats = show
                },{ open(Menu.TOOLS) })
            } else {
                FinderTools(s,livePhoto,settingsFrame,quickFrame,::open,ratio = {
                    val show = !quickFrame
                    finishTools(); s.cancel(); quickFrame = show
                },toggleLive = toggle@{
                    if (s.saving || s.loading) return@toggle
                    finishTools()
                    s.cancel()
                    if (!livePhoto && photoSpec.hdr) photoSpec = photoSpec.copy(hdr = false)
                    livePhoto = !livePhoto
                    if (!livePhoto) rig.companionVideo = false
                    // 开实况时顺便要麦克风，实况短片才带环境声；拒绝授权仍保留无声实况。
                    if (livePhoto) requestLiveAudio()
                    message(when {
                        !livePhoto -> "实况已关"
                        audioGranted -> "实况已开 · 保留完整原图，声音以预录状态为准"
                        else -> "实况已开 · 允许麦克风后录下声音"
                    })
                },rig = rig,closeCamera = if (cameraTray) ::finishTools else null)
                SymbolButton(Mark.PHOTO,"导入参考照",enabled = unlocked) { finishTools(); importPose() }
            }
        },finder = {
            val base = if (settingsFrame.ratio == PhotoRatio.FILL) null else PhotoRatio.STANDARD.aspect(horizontal)
            val size = base?.let { Modifier.aspectRatio(it) } ?: Modifier.fillMaxSize()
            Box(size.testTag("photo-finder").dismissFilters(color.opened,::closeColor).clipToBounds().background(Color.Black).onSizeChanged { s.viewport = it }) {
                if (allowed) AndroidView({ photoView },Modifier.fillMaxSize())
                if (depthFresh && allowed) depthFrame?.layer?.let {
                    Image(it.asImageBitmap(),null,Modifier.insideFrame(geometry).fillMaxSize(),contentScale=ContentScale.FillBounds)
                }
                CaptureFlash(shutterEvent, binding != null)
                if (allowed || quickFrame || s.mode != Mode.FRAME) {
                    FrameShade(geometry,settingsFrame.mask)
                    Box(Modifier.insideFrame(geometry).clipToBounds()
                        .then(if (quickFrame || !unlocked) Modifier else Modifier.finderGesture(s.zoom,s,if (color.opened) null else rig))) {
                        Overlay(s,frame)
                    }
                    if (s.ready && !quickFrame && unlocked && !color.opened) FocusIndicator(rig, s)
                    if (quickFrame) PositionHandle(geometry) { setFrame(settingsFrame.copy(offset = it)) }
                }
            }
        },hints = {
            val label = when {
                s.loading -> "正在提取姿势和轮廓…"
                !allowed -> "可先导入参考照"
                s.error.isNotEmpty() -> s.error
                !s.ready -> "正在连接相机…"
                s.mode == Mode.LENS -> when {
                    lens == null || frame == null -> "请先标定当前手机镜头"
                    !frame.covered -> "目标超出取景范围，请换广角或后退"
                    else -> "${gear.name} · 当前水平视场 ${lens.effectiveDegrees(scale).pretty()}°"
                }
                s.mode == Mode.SCENE -> if (s.locked) s.scene?.label ?: "正在锁定无人背景…" else "固定机位，让人物离开画面"
                s.professional -> ""
                s.coach -> {
                    val tip = s.session?.advice.orEmpty()
                    when {
                        s.scenery && s.showLevel && kotlin.math.abs(s.level ?: 0f) > 5f -> "调平手机"
                        tip.isNotEmpty() -> tip
                        s.scenery -> ""
                        else -> s.tip.text
                    }
                }
                else -> s.tip.text
            }
            val bottom = Modifier.align(Alignment.BottomCenter).padding(6.dp)
            val permissionRequest: () -> Unit = {
                if (settings) {
                    val uri = Uri.fromParts("package",packageName,null)
                    runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,uri)) }
                        .onFailure { message("请在系统设置中允许「照着拍」使用相机") }
                } else ask.launch(CAMERA)
            }
            if (!allowed && !s.loading && s.mode == Mode.FRAME && tray is Mode) {
                CameraPermission(settings,permissionRequest)
            } else {
                if (s.seconds == 0 && quickFrame && s.error.isEmpty()) {
                    val hint = if (s.box == s.viewport) "选择下方比例" else "拖动画面调整位置"
                    Text("${settingsFrame.ratio.label} · $hint",Modifier.align(Alignment.TopCenter).padding(8.dp)
                        .background(card,CircleShape).padding(14.dp,8.dp),color = Color.White)
                } else if (s.saving || s.seconds != 0 || (tray is Mode && s.menu == null && rig.focusMark == null) || !s.ready || s.error.isNotEmpty()) Guidance(s,label)
                if (!allowed && !s.loading && !quickFrame) Button(permissionRequest,bottom) {
                    Text(if (settings) "前往设置授权" else "开启相机")
                } else if (s.error.isNotEmpty()) Button({ binding = Any() },bottom) { Text("重试") }
                else if (s.seconds == 0 && livePhoto && s.ready && !quickFrame && !cameraTray && photoInfo.liveStatus.isNotBlank())
                    Text(photoInfo.liveStatus + if (color.grade != null) " · 动态保留原色" else "", bottom.background(Color.Black.copy(.65f),CircleShape).padding(10.dp,5.dp),
                        color = gold, style = MaterialTheme.typography.labelSmall)
                else if (s.seconds == 0 && metrics.isNotEmpty()) Text(metrics,bottom.background(Color.Black.copy(.75f)).padding(5.dp),
                    style = MaterialTheme.typography.labelSmall)
            }
        },tray = {
            if (s.professional && tray is Mode) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState(),reverseScrolling=true)) {
                    ProStrip(rig,s.zoom,depth,depthReason,{ s.depth=it; compareDepth=false },
                        compareDepth,{compareDepth=!compareDepth},when {
                            compareDepth -> "原画对比 · 再点眼睛返回"
                            !depthFresh || depthFrame?.layer==null -> "模拟景深暂停 · 点按清晰主体"
                            else -> "模拟景深 · 点按换主体"
                        })
                }
            } else AnimatedTray(tray) { current ->
                when (current) {
                    ToolTray.COLOR -> ColorBar(color,output,s,saveBoth = {
                        setFrame(settingsFrame.copy(output = PhotoOutput.BOTH))
                        message("已切换为原图和成片")
                    },done = ::finishTools)
                    ToolTray.RATIO -> FrameTray(settingsFrame,::setFrame,{ custom ->
                        open(Menu.FRAME); openCustom = custom
                    },::finishTools)
                    ToolTray.ADJUST -> PoseAdjustments(s,::finishTools)
                    ToolTray.GRID -> {
                        Strip {
                            for (f in Framing.entries) Segment(f.label,s.framing == f) {
                                s.framing = f
                                s.resetHint()
                                rememberGuide()
                            }
                        }
                        Strip {
                            Segment("水平参考线",s.showLevel) {
                                s.showLevel = !s.showLevel
                                guidePrefs.edit().putBoolean("level",s.showLevel).apply()
                            }
                            TextButton(::finishTools) { Text("完成") }
                        }
                    }
                    ToolTray.FORMAT -> {
                        Strip {
                            Segment("JPG",!photoInfo.effective.raw && !photoInfo.effective.hdr) {
                                photoSpec = photoSpec.copy(raw=false,hdr=false)
                            }
                            if (photoInfo.limits.raw && !livePhoto) Segment("RAW + JPG",photoInfo.effective.raw) {
                                photoSpec = photoSpec.copy(raw=true,hdr=false)
                            }
                            if (photoInfo.limits.hdr && !livePhoto) Segment("HDR",photoInfo.effective.hdr) {
                                photoSpec = photoSpec.copy(raw=false,hdr=true)
                            }
                            TextButton({ formats=false; cameraTray=true }) { Text("更多规格") }
                            TextButton(::finishTools) { Text("完成") }
                        }
                        if (photoInfo.limits.lenses.size>1) Strip {
                            for (choice in photoInfo.limits.lenses) Segment(choice.label,choice.key==photoInfo.effective.lens) {
                                photoSpec = photoSpec.copy(lens=choice.key)
                            }
                        }
                        if (photoInfo.actual.isNotEmpty()) Note(photoInfo.actual)
                    }
                    ToolTray.CAMERA -> CameraTray(rig,livePhoto,{ livePhoto = it; if (it) requestLiveAudio() },
                        photoSpec,{ photoSpec = it.normalized() },photoInfo,{ format ->
                            rig.motionFormat = format
                            prefs.edit().putString(MotionFormat.KEY, format.name).apply()
                        },::finishTools)
                    is Mode -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        if (s.ready && s.zoom.available) {
                            if (unlocked && s.seconds == 0) ZoomBar(s.zoom)
                            else Spacer(Modifier.height(48.dp))
                        }
                        if (s.scenery) Strip {
                            val automatic = s.autoFood && s.session?.foodDetected == true
                            Segment(if (automatic) "美食辅助 · 自动" else "美食辅助",s.food || automatic) {
                                s.food = !(s.food || automatic)
                                s.autoFood = false
                            }
                            if (!s.autoFood && !s.front) TextButton({ s.autoFood = true; s.food = false }) { Text("恢复自动") }
                        }
                        ContextBar(s,current,camera,::open)
                    }
                    else -> Unit
                }
            }
        },modes = {
            if (!wideDock) {
                gridButton()
                filterButton()
            }
            if (s.professional) {
                ModeKey("照片",false,unlocked,::leavePro)
                ModeKey("专业",true,unlocked) { finishTools() }
            } else {
                for (mode in listOf(Mode.FRAME,Mode.POSE)) {
                    ModeKey(mode.label,s.mode == mode && !s.professional && !s.scenery,unlocked) {
                        finishTools()
                        if (mode == Mode.POSE && (s.template == null || s.mode == Mode.POSE)) open(Menu.LIBRARY)
                        else {
                            if (mode == Mode.FRAME) s.returnToPhoto() else s.select(mode)
                        }
                    }
                }
                ModeKey("景物",s.scenery,unlocked) {
                    finishTools()
                    s.select(Mode.FRAME)
                    s.chooseGuide(GuideChoice.SCENERY)
                }
                ModeKey("专业",s.professional,unlocked) {
                    finishTools()
                    s.select(Mode.FRAME)
                    s.professional = true
                }
            }
            ModeKey("视频",false,unlocked && allowed) {
                if (!s.saving && allowed) { finishTools(); s.professional = false; video = true }
            }
        },dock = {
            RecentButton(recent,unlocked) { s.cancel(); reviewRecent() }
            if (wideDock) gridButton()
            val ordinary = s.mode == Mode.FRAME && !s.professional && s.seconds == 0
            val repeat = ordinary && s.session?.repeatReady == true
            val enabled = s.ready && !s.zoom.pending && !s.loading && !color.busy && (!s.saving || repeat) &&
                !rig.pro.applying && !color.comparing && !compareDepth
            CaptureButton(enabled,"拍照",s.canShootNow,s.saving && !enabled,hold = {
                if (!ordinary) {
                    message("请切回普通照片并关闭倒计时后连拍")
                    ({})
                } else {
                    s.cancel()
                    s.session?.startBurst(s.shot) ?: {}
                }
            }) { click ->
                val mode = when {
                    s.professional -> "pro"
                    s.scenery -> "scenery"
                    else -> "photo"
                }
                s.manualShot { s.session?.takePicture(it,rapid = ordinary,mode = mode,click = click) }
            }
            if (wideDock) filterButton()
            DockShortcut(if (s.front) "切后置" else "切前置",Mark.FLIP,unlocked,s.front) {
                if (!s.saving) { s.front = !s.front }
            }
        })
        if (color.choosingReference) Panel("参考照片配色", { color.choosingReference = false }) {
            Text("选一张有权使用的照片，再对准要拍的场景。匹配后只在本机保存色表，不保存参考照片。相似光线下效果更好。")
            Button({ chooseFile { pickColor.launch(Unit); color.choosingReference = false } }, enabled = !color.busy) {
                Text("选择配色照片")
            }
            s.photo?.let { image ->
                OutlinedButton({ color.reference(image) }, enabled = !color.busy) { Text("使用当前参考照片") }
            }
        }
        if (color.managing && !color.importing) LutManager(color, ::importLut)
        if (color.importing) LutImportPanel(color,::importLut,::extractLut)
        when (s.menu) {
            Menu.SAVE -> s.template?.let {
                SavePanel(it, s.photo, ::close) { id -> s.templateId = id; close(); message("模板已保存") }
            }
            Menu.LIBRARY -> LibraryPanel(::close, ::importPose, s::load, s::onTemplateDeleted)
            Menu.RECIPES -> RecipePanel(s, Recipe.capture(s,settingsFrame,gear,color),color,::close) { name, ready ->
                ready.applyTo(s,color)
                setFrame(ready.recipe.frameFor(settingsFrame))
                recipeGear = ready.recipe.gear
                message("已套用「$name」")
            }
            Menu.GEAR -> key(s.front, lensKey) {
                GearPanel(profiles, gear, calibration, camera, horizontal, ::close) { list, chosen, measured ->
                    recipeGear = null
                    profiles = list.filterNot { it == chosen } + chosen
                    calibration = measured
                    prefs.edit().putString("gears", Json.encodeToString(profiles))
                        .setPhoneCalibration(s.front, measured, lensKey).apply()
                    close()
                }
            }
            Menu.SELFIE -> Panel("自动自拍", ::close) {
                Note(if (s.mode == Mode.POSE) "露出脸、双肩、髋部和模板里的手腕脚踝，站稳后倒数，只拍一张。"
                    else "脸、双肩和髋部入框并站稳后开始倒数，只拍一张。")
                Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (n in listOf(3,5)) Button({
                        s.seconds = n
                        close()
                    }, Modifier.weight(1f).heightIn(min = 52.dp), enabled = s.ready && !s.saving && s.error.isBlank() && (s.mode == Mode.FRAME || !s.template?.joints.isNullOrEmpty())) {
                        Text("$n 秒")
                    }
                }
                Choice("语音倒数（需离线中文语音）", s.voice) { s.voice = it }
            }
            Menu.FRAME -> Panel("画幅与保存",::close) {
                FrameOptions(settingsFrame,s.viewport,horizontal,openCustom,livePhoto,rig.companionVideo,photoSpec,::setFrame)
            }
            Menu.RECOVERY -> pending.firstOrNull()?.let { file ->
                key(file) { RecoveryPanel(file, ::close, ::message, captures) }
            }
            Menu.TOOLS -> Panel("相机设置",::close) {
                if (pending.isNotEmpty()) Group {
                    LinkRow(Mark.SAVE,"待恢复照片","${pending.size} 张") { open(Menu.RECOVERY) }
                }
                ToolGrid(
                    ToolAction(Mark.PALETTE,"色彩",color.name,unlocked) {
                        finishTools()
                        color.opened = true
                    },
                    ToolAction(Mark.CAMERA,"专业相机",photoInfo.actual.ifBlank { "镜头与画质" },unlocked) {
                        finishTools()
                        cameraTray = true
                    },
                    ToolAction(Mark.POSE,"模板库","选择姿势",unlocked) { open(Menu.LIBRARY) },
                    ToolAction(Mark.STACK,"摄影配方","复用拍摄设置",unlocked) { open(Menu.RECIPES) }
                )
                Group {
                    LinkRow(Mark.FRAME,"画幅与保存","${settingsFrame.ratio.label} · ${output.label}") { open(Menu.FRAME) }
                }
                SectionLabel("照片指导")
                Strip {
                    for (choice in GuideChoice.entries) {
                        val selected = if (s.framing == Framing.FREE) GuideChoice.OFF else s.guide
                        Segment(if (choice == GuideChoice.SCENERY) "景物指导" else choice.label, selected == choice) {
                            s.chooseGuide(choice)
                            rememberGuide()
                        }
                    }
                }
                SectionLabel("构图网格")
                Strip {
                    for (f in Framing.entries) Segment(f.label,s.framing == f) {
                        s.cancel()
                        s.framing = f
                        rememberGuide()
                        s.resetHint()
                    }
                }
                SectionLabel("专业工具")
                Group {
                    LinkRow(Mark.LOCK,"锁定背景","固定机位，换人拍摄",enabled = unlocked) { s.select(Mode.SCENE) }
                    HorizontalDivider()
                    LinkRow(Mark.LENS,"镜头模拟","器材与视场标定",enabled = unlocked) { s.select(Mode.LENS) }
                }
                SectionLabel("取景辅助")
                Group {
                    Choice("水平参考线",s.showLevel) { s.showLevel = it; guidePrefs.edit().putBoolean("level",it).apply() }
                    HorizontalDivider()
                    Choice("显示姿势分项",s.showScore) { s.showScore = it; guidePrefs.edit().putBoolean("score",it).apply() }
                }
                SectionLabel("应用")
                Group {
                    LinkRow(Mark.PULSE,"性能与诊断") { open(Menu.DIAGNOSTICS) }
                    HorizontalDivider()
                    LinkRow(Mark.INFO,"关于与更新","v${BuildConfig.VERSION_NAME}") { open(Menu.ABOUT) }
                }
            }
            Menu.DIAGNOSTICS -> Panel("性能与诊断",{ open(Menu.TOOLS) }) {
                Group { Choice("显示性能采样",s.diagnostics) { s.diagnostics = it } }
                Note("取景保留最近 600 组，快门耗时保留本次打开的最近 100 次。记录不包含照片或关节坐标。")
                Group {
                    LinkRow(Mark.PULSE,"导出 CSV","${s.samples.count} 组",s.samples.count > 0) {
                        exportKind = "preview"
                        chooseFile { export.launch("FrameGuide-performance.csv") }
                    }
                    HorizontalDivider()
                    LinkRow(Mark.PULSE,"导出调色耗时与峰值 PSS","${GradeProbe.count} 组",GradeProbe.count > 0) {
                        exportKind = "grade"
                        chooseFile { export.launch("FrameGuide-grade.csv") }
                    }
                    HorizontalDivider()
                    LinkRow(Mark.CAMERA,"导出快门与保存耗时","${captureLog.count} 组",captureLog.count > 0) {
                        exportKind = "capture"
                        chooseFile { export.launch("FrameGuide-capture.csv") }
                    }
                    HorizontalDivider()
                    LinkRow(Mark.CAMERA,"导出专业相机报告",if (photoInfo.lastCapture == null) "先用专业模式拍摄" else "请求、回报与 EXIF",photoInfo.lastCapture != null) {
                        exportKind = "sensor"
                        chooseFile { export.launch("FrameGuide-camera.csv") }
                    }
                    HorizontalDivider()
                    LinkRow(Mark.TRASH,"清空记录",enabled = s.samples.count > 0 || GradeProbe.count > 0 || captureLog.count > 0 || photoInfo.lastCapture != null) {
                        photoInfo.lastCapture = null
                        captureLog.clear()
                        s.samples.clear()
                        GradeProbe.clear()
                    }
                }
            }
            Menu.EDIT -> Unit
            Menu.ABOUT -> AboutDialog(state = about, onCheck = { about.checkForUpdate(scope) },
                onBrowser = { about.openInBrowser() },
                onPickLocal = { chooseFile { pickApk.launch(arrayOf("application/vnd.android.package-archive","application/octet-stream")) } },
                onDismiss = { open(Menu.TOOLS) })
            null -> Unit
        }
    }
}
