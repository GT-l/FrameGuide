package com.frameguide

import androidx.compose.animation.animateColorAsState
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.gestures.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

// 在组合期间读取强度与按压状态，保证仅滑动或按住也会重新提交参数。
@Composable internal fun BindGrade(state: ColorState, apply: (photo: Grade?, preview: Grade?) -> Unit) {
    val photo = state.grade
    val preview = state.preview
    SideEffect { apply(photo, preview) }
}

// 未授权或色彩库管理页只显示色表，不展示上一次取景画面。
@Composable internal fun Swatch(entry: LutEntry?, modifier: Modifier = Modifier) {
    val palette = remember(entry?.colors) {
        val table = entry?.colors?.takeIf { it.size == LutEntry.chart.size } ?: LutEntry.chart
        listOf(5, 4, 0, 1, 2, 3).map { Color(table[it] or (255 shl 24)) }
    }
    Box(modifier.size(58.dp,52.dp).clip(RoundedCornerShape(11.dp)).background(Brush.linearGradient(palette)))
}

@Composable private fun StyleStrip(state: ColorState) {
    DisposableEffect(state.filters) { onDispose { state.filters.frame.value = null } }
    val entries = remember(state.entries) { state.entries.sortedByDescending { it.favorite } }
    val list = rememberLazyListState(initialFirstVisibleItemIndex =
        entries.indexOfFirst { it.id == state.selected }.coerceAtLeast(0))
    LaunchedEffect(state.selected,entries) {
        val index = entries.indexOfFirst { it.id == state.selected }+1
        val layout = list.layoutInfo
        val visible = layout.visibleItemsInfo.any {
            it.index == index && it.offset >= layout.viewportStartOffset &&
                it.offset + it.size <= layout.viewportEndOffset
        }
        if (index == 0 || !visible) {
            val target = (index-1).coerceAtLeast(0)
            list.scrollToItem(target)
        }
    }
    LazyRow(Modifier.fillMaxWidth(),state = list,horizontalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(horizontal = 6.dp)) {
        item("original") { StyleTile(null,state) }
        items(entries,key = {it.id}) { StyleTile(it,state) }
    }
}

@Composable private fun StrengthRow(state: ColorState) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp),verticalAlignment = Alignment.CenterVertically) {
        Text("${(state.strength*100).roundToInt()}%",Modifier.widthIn(min = 44.dp),color = gold,fontSize = 14.sp)
        RoundSlider(state.strength,{ state.strength = it },Modifier.weight(1f).padding(horizontal = 8.dp)
            .semantics { contentDescription = "调色强度" })
        CompareOriginal(state)
    }
}

@Composable internal fun CompareOriginal(state: ColorState) {
    val comparing = state.comparing
    // 读屏双击没有按压结束事件，提供稳定名称、明确的开关状态和原路退出。
    // 实体触摸仍按下即看原色，抬手、拖出、返回、离开托盘均恢复调色。
    BackHandler(comparing) { state.comparing = false }
    DisposableEffect(state) { onDispose { state.comparing = false } }
    Box(Modifier.heightIn(min = 48.dp).background(Color(0xff37383c),RoundedCornerShape(16.dp))
        .semantics(mergeDescendants = true) {
            role = Role.Switch
            contentDescription = "原色对比"
            toggleableState = ToggleableState(comparing)
            stateDescription = if (comparing) "已开启，正在显示原色，结束后可拍摄" else "已关闭，正在显示调色"
            onClick(if (comparing) "结束对比并恢复调色" else "查看原色") {
                state.comparing = !state.comparing
                true
            }
        }.pointerInput(state) {
            detectTapGestures(onPress = {
                state.comparing = true
                try { tryAwaitRelease() } finally { state.comparing = false }
            })
        }.padding(horizontal = 12.dp),contentAlignment = Alignment.Center) {
        Text(if (comparing) "原色预览" else "按住对比",color = Color.White,fontSize = 13.sp)
    }
}

// The first tap closes the tray. Pinch, drag and long press leave it open.
internal fun Modifier.dismissFilters(open: Boolean, close: () -> Unit): Modifier =
    if (!open) this else pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var tap = true
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.size != 1 || event.changes.first().uptimeMillis-down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis || (event.changes.first().position - down.position).getDistance() >
                    viewConfiguration.touchSlop) tap = false
            } while (event.changes.any { it.pressed })
            if (tap) close()
        }
    }

@Composable internal fun VideoColorBar(state: ColorState, zoom: CameraZoom, done: () -> Unit) {
    ColorBar(state, PhotoOutput.CROP, null, zoom = zoom, done = done)
}

// 65 阶文件一次只解析一个；最多两个小窗并发着色，避免抢占相机分析与 GL 渲染。
private val thumbnailReader = Semaphore(1)
private val thumbnailWorkers = Semaphore(2)

@Composable private fun FilterWindow(entry: LutEntry?, state: ColorState, side: Dp) {
    val frames = state.filters
    val tone by rememberUpdatedState(state.tone)
    val strength by rememberUpdatedState(if (entry?.id == state.selected) state.strength else 1f)
    val preview by produceState<android.graphics.Bitmap?>(null, entry?.id, frames) {
        withContext(Dispatchers.Default) {
            var colorizer: ThumbnailColorizer? = null
            var last: IntArray? = null
            var lastTone = neutralTone
            var lastStrength = -1f
            var session = Long.MIN_VALUE
            try {
                frames.frame.collect { pixels ->
                    if (pixels == null) {
                        value = null
                        last = null
                        return@collect
                    }
                    if (colorizer == null) {
                        val cube = entry?.let {
                            thumbnailReader.withPermit { withContext(Dispatchers.IO) { state.thumbnailLut(it) } }
                        }
                        colorizer = ThumbnailColorizer(cube)
                    }
                    thumbnailWorkers.withPermit {
                        // 等到实际可用的计算槽后才取最新帧；绝不积压旧画面。
                        val token = frames.generation
                        val current = frames.frame.value ?: return@withPermit
                        val level = strength
                        val adjustment = tone
                        if (session == token && lastStrength == level && lastTone == adjustment && last.contentEquals(current)) return@withPermit
                        val then = android.os.SystemClock.elapsedRealtime()
                        val bitmap = checkNotNull(colorizer).tile(current, level, adjustment)
                        frames.recordWork(token, android.os.SystemClock.elapsedRealtime() - then)
                        if (currentCoroutineContext().isActive && frames.generation == token &&
                            frames.frame.value != null) {
                            value = bitmap
                            last = current
                            lastStrength = level
                            lastTone = adjustment
                            session = token
                        } else bitmap.recycle()
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { value = null }
            catch (_: OutOfMemoryError) { value = null }
        }
    }
    val tile = preview
    val shape = Modifier.size(side).clip(RoundedCornerShape(11.dp))
    if (tile == null) Swatch(entry,shape)
    else Image(tile.asImageBitmap(), null, shape, filterQuality = FilterQuality.Medium)
}

@Composable private fun StyleTile(entry: LutEntry?, state: ColorState) {
    val chosen = entry?.id == state.selected
    val width = with(LocalDensity.current) { (32.sp.toDp()+22.dp).coerceIn(54.dp,90.dp) }
    val stroke by animateColorAsState(if (chosen) gold else Color.Transparent,
        if (LocalMotionEnabled.current) tween(Motion.quick) else snap(),label = "filmstrip")
    val shape = RoundedCornerShape(12.dp)
    Box(Modifier.size(width,52.dp).namedAction(entry?.name ?: "原色")
        .clip(shape).border(2.dp,stroke,shape)
        .selectable(chosen,enabled = !state.busy,role = Role.RadioButton) {
            if (entry == null) state.reset() else state.select(entry)
        },contentAlignment = Alignment.BottomCenter) {
        Box(Modifier.align(Alignment.Center)) { FilterWindow(entry,state,52.dp) }
        Text(entry?.name ?: "原色",Modifier.padding(2.dp).background(Color.Black.copy(.68f),RoundedCornerShape(6.dp))
            .padding(horizontal = 4.dp),color = if (chosen) gold else Color.White,fontSize = 11.sp,
            maxLines = 1,overflow = TextOverflow.Ellipsis)
    }
}

private const val ZOOM_CONTROL = -2
private const val STRENGTH_CONTROL = -1

@Composable internal fun ColorBar(state: ColorState, output: PhotoOutput, studio: Studio?,
    saveBoth: (() -> Unit)? = null, zoom: CameraZoom? = studio?.zoom, done: () -> Unit) {
    var edit by remember(state) { mutableStateOf(false) }
    var parameter by remember(state.selected) { mutableIntStateOf(STRENGTH_CONTROL) }
    val matching = studio != null && state.target != null
    BackHandler(edit && !matching) { edit = false }
    DisposableEffect(state) { onDispose { state.comparing = false } }
    Column(Modifier.fillMaxWidth().testTag("filter-dock"),horizontalAlignment = Alignment.CenterHorizontally) {
        if (edit && !matching) {
            if (parameter == ZOOM_CONTROL && zoom?.available == true) ZoomBar(zoom)
            else if (parameter >= 0) DevelopSlider(state,parameter)
            else if (state.selected != null) StrengthRow(state)
            else if (state.adjusted) CompareOriginal(state)
        }
        Row(Modifier.fillMaxWidth().height(52.dp),verticalAlignment = Alignment.CenterVertically) {
            if (!matching && edit) SymbolButton(Mark.BACK,"返回滤镜列表") { edit = false }
            Box(Modifier.weight(1f)) {
                when {
                    matching && studio != null -> Strip {
                        Button({ studio.session?.let { state.match(it,studio.shot.geometry) } },
                            enabled = studio.ready && !state.busy) { Text(if (studio.ready) "匹配当前画面" else "请先开启相机") }
                        TextButton(state::cancelMatch,enabled = !state.busy) { Text("取消配色") }
                    }
                    !edit -> StyleStrip(state)
                    else -> Strip {
                        if (state.selected != null) Segment("强度",parameter == STRENGTH_CONTROL) { parameter = STRENGTH_CONTROL }
                        if (output == PhotoOutput.ORIGINAL && saveBoth != null)
                            TextButton(saveBoth,enabled = !state.busy && studio?.saving != true) { Text("同时保存成片") }
                        if (zoom?.available == true) Segment("变焦",parameter == ZOOM_CONTROL) { parameter = ZOOM_CONTROL }
                        developLabels.forEachIndexed { i,label ->
                            Segment(label,parameter == i) { parameter = if (parameter == i) STRENGTH_CONTROL else i }
                        }
                        TextButton({ state.tone = Develop() }) { Text("重置后期") }
                        if (studio != null) {
                            TextButton({ state.choosingReference = true },enabled = !state.busy) { Text("参考配色") }
                            TextButton({ state.importing = true },enabled = !state.busy) { Text("导入 LUT") }
                            TextButton({ state.managing = true },enabled = !state.busy) { Text("管理") }
                        }
                    }
                }
            }
            if (!matching && !edit) SymbolButton(Mark.SETTINGS,"滤镜调节") { edit = true }
            SymbolButton(Mark.CLOSE,"收起滤镜", action = done)
        }
    }
}

@Composable internal fun LutImportPanel(state: ColorState, pickCube: () -> Unit, pickPhotos: (String) -> Unit) {
    var name by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    val progress = state.extractionProgress
    val dismiss: () -> Unit = {
        if (progress != null) state.cancelExtraction()
        else if (!state.busy) state.importing = false
    }
    Panel("导入 LUT",dismiss, canDismiss = !state.busy || (progress != null && progress.first < progress.second), footer = {
        Column(Modifier.fillMaxWidth()) {
            if (progress != null) {
                val (done,total) = progress
                Text(if (done < total) "正在读取 ${done+1}/$total 张照片" else "正在生成并保存色表")
                LinearProgressIndicator(progress = { done.toFloat() / total.coerceAtLeast(1) }, modifier = Modifier.fillMaxWidth())
                TextButton(state::cancelExtraction,Modifier.fillMaxWidth(),enabled = done < total) { Text("取消提取") }
            } else Button({ pickPhotos(name) },Modifier.fillMaxWidth(),enabled = !state.busy) {
                Text("选择照片并提取")
            }
        }
    }) {
        Note("仅在本机处理并保存色表，不保存所选照片。")
        OutlinedButton(pickCube,Modifier.fillMaxWidth(),enabled = !state.busy) {
            Text("导入 .cube 文件")
        }
        SectionLabel("从照片提取风格")
        Note("选择 1–$STYLE_PHOTO_LIMIT 张风格相近的照片，按每张图等权提取整体色调、明暗与饱和度。没有原始照片时只能近似生成 LUT，不能还原原滤镜或局部修图。")
        OutlinedTextField(name,{ name = it.take(48) },Modifier.fillMaxWidth(),label = { Text("自定义名称（可选）") },
            placeholder = { Text("留空自动命名") },singleLine = true,enabled = !state.busy)
    }
}

@Composable internal fun LutManager(state: ColorState, pick: () -> Unit) {
    var category by remember { mutableStateOf<String?>(null) }
    var favorites by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<LutEntry?>(null) }
    var editing by remember { mutableStateOf<LutEntry?>(null) }
    if (editing == null) Panel("色彩库", { state.managing = false }) {
        Note("本机色表 · SDR 3D .cube · 17、33 或 65 阶 · 最大 20 MiB")
        Button(pick, Modifier.fillMaxWidth(), enabled = !state.busy) { Text("导入 .cube 文件") }
        OutlinedButton({ state.importing = true }, Modifier.fillMaxWidth(), enabled = !state.busy) {
            Text("从照片提取 LUT")
        }
        Strip {
            Segment("全部",category == null && !favorites) { category = null; favorites = false }
            Segment("收藏",favorites) { favorites = true; category = null }
            for (group in state.entries.map { it.category }.distinct()) {
                Segment(group,category == group) { category = group; favorites = false }
            }
        }
        val visible = state.entries.filter { (!favorites || it.favorite) && (category == null || it.category == category) }
        if (visible.isEmpty()) Text("当前分类为空")
        for (entry in visible) key(entry.id) {
            Group {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Swatch(entry)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(entry.name)
                    Text("${entry.category} · ${entry.size} 阶", style = MaterialTheme.typography.labelSmall)
                }
                TextButton({ state.select(entry); state.managing = false },
                    Modifier.namedAction("应用色彩「${entry.name}」"),enabled = !state.busy) { Text("应用") }
            }
            Strip {
                val favorite = if (entry.favorite) "取消收藏" else "加入收藏"
                TextButton({ state.update(entry.copy(favorite = !entry.favorite)) },
                    Modifier.namedAction("${favorite}色彩「${entry.name}」"), enabled = !state.busy) {
                    Text(favorite)
                }
                if (!entry.builtIn) {
                    TextButton({ editing = entry },Modifier.namedAction("编辑色彩「${entry.name}」"),enabled = !state.busy) { Text("编辑") }
                    TextButton({ deleting = entry },Modifier.namedAction("删除色彩「${entry.name}」"),enabled = !state.busy) { Text("删除") }
                }
            }
            }
        }
    }
    editing?.let { entry ->
        var name by remember { mutableStateOf(entry.name) }
        var group by remember { mutableStateOf(entry.category) }
        Panel("编辑色彩",{ editing = null }, footer = {
            Button({
                state.update(entry.copy(name = name.trim(),category = group.trim()))
                category = null
                editing = null
            },Modifier.fillMaxWidth(),enabled = name.isNotBlank() && group.isNotBlank()) { Text("保存") }
        }) {
            OutlinedTextField(name,{ name = it.take(48) },Modifier.fillMaxWidth(),label = { Text("名称") },singleLine = true)
            OutlinedTextField(group,{ group = it.take(20) },Modifier.fillMaxWidth(),label = { Text("分类") },singleLine = true)
        }
    }
    deleting?.let { entry ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("删除「${entry.name}」？") },
            text = { Text("仅删除应用内的副本，导入来源和已拍照片会保留。") },
            confirmButton = { TextButton({ state.remove(entry); deleting = null; category = null }) { Text("确认删除",color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ deleting = null }) { Text("取消") } })
    }
}
