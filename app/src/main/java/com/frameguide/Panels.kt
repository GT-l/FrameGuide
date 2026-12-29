package com.frameguide

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.*
import java.util.Locale

@Composable internal fun Strip(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
        content = content)
}

@Composable internal fun Sheet(
    title: String, dismiss: () -> Unit, secondary: @Composable () -> Unit = {},
    body: @Composable (Modifier) -> Unit
) {
    val latestDismiss by rememberUpdatedState(dismiss)
    // Dialog 使用完整窗口，由内容统一避开状态栏、导航栏、刘海和输入法。
    Dialog(dismiss,DialogProperties(usePlatformDefaultWidth = false,decorFitsSystemWindows = false)) {
        val density = LocalDensity.current
        val threshold = with(density) { 75.dp.toPx() }
        var offset by remember { mutableFloatStateOf(0f) }
        var dragging by remember { mutableStateOf(false) }
        val position by animateFloatAsState(offset,if (dragging) snap() else spring(.82f,560f),label = "sheet drag")
        val motion = LocalMotionEnabled.current
        val enter = remember { Animatable(if (motion) 0f else 1f) }
        LaunchedEffect(motion) {
            if (motion) enter.animateTo(1f,tween(235,easing = FastOutSlowInEasing)) else enter.snapTo(1f)
        }
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.matchParentSize().clickable(remember { MutableInteractionSource() },null) {
                latestDismiss()
            }.clearAndSetSemantics {})
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding(),
                contentAlignment = Alignment.BottomCenter) {
                val compact = maxHeight < 360.dp
                val limit = if (compact) maxHeight else maxHeight * .93f
                // 先限制可用高度，再让内容自然确定短弹窗高度。滚动区只分配剩下的空间。
                Surface(Modifier.widthIn(max = 580.dp).fillMaxWidth().heightIn(max = limit)
                    .graphicsLayer { translationY = (1-enter.value)*threshold+position; alpha = enter.value },
                    color = MaterialTheme.colorScheme.surface,shape = RoundedCornerShape(topStart = 29.dp,topEnd = 29.dp)) {
                    Column(Modifier.padding(horizontal = if (compact) 12.dp else 18.dp)
                        .padding(bottom = if (compact) 6.dp else 12.dp)) {
                        Column(Modifier.fillMaxWidth().pointerInput(threshold) {
                            detectVerticalDragGestures(
                                onDragStart = { dragging = true },
                                onDragEnd = {
                                    dragging = false
                                    if (offset >= threshold) latestDismiss()
                                    offset = 0f
                                },
                                onDragCancel = { dragging = false; offset = 0f }
                            ) { change,dy -> change.consume(); offset = (offset+dy).coerceAtLeast(0f) }
                        },horizontalAlignment = Alignment.CenterHorizontally) {
                            Spacer(Modifier.height(if (compact) 4.dp else 9.dp))
                            Box(Modifier.size(38.dp,5.dp).background(Color(0xff616167),CircleShape))
                            Row(Modifier.fillMaxWidth().padding(vertical = if (compact) 2.dp else 6.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text(title,Modifier.weight(1f),fontSize = 22.sp,fontWeight = FontWeight.Bold,
                                    maxLines = if (compact) 1 else 2,overflow = TextOverflow.Ellipsis)
                                secondary()
                                SymbolButton(Mark.CLOSE,"关闭") { latestDismiss() }
                            }
                        }
                        body(Modifier.weight(1f,fill = false).fillMaxWidth())
                    }
                }
            }
        }
    }
}

@Composable internal fun Panel(title: String, dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Sheet(title, dismiss) { modifier ->
        Column(modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable internal fun Choice(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).toggleable(checked, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked,null,colors = SwitchDefaults.colors(checkedTrackColor = mint,checkedThumbColor = Color.Black))
    }
}

@Composable private fun Categories(value: String, options: List<String>, select: (String) -> Unit) {
    Strip { options.forEach { Segment(it,value == it) { select(it) } } }
}

@Composable internal fun SavePanel(template: Template, photo: Bitmap?, close: () -> Unit, saved: (Long) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf("") }
    var category by remember { mutableStateOf(categories.first()) }
    var thumb by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    Panel("保存到模板库", { if (!busy) close() }) {
        OutlinedTextField(title, { title = it.take(40) }, Modifier.fillMaxWidth(), shape = panelShape, label = { Text("模板名称") }, singleLine = true)
        Categories(category, categories) { category = it }
        Note("默认只保存姿势和编辑参数，原图留在相册。")
        if (photo != null) Choice("附带参考小图（最长边 384 px）", thumb) { thumb = it }
        if (error) Text("保存失败，请检查存储空间。原有模板已保留。")
        Button({
            busy = true
            val entry = StudioDatabase.Entry().also {
                it.title = title.trim()
                it.category = category
                it.created = System.currentTimeMillis()
                it.version = 1
                it.geometry = template.encode()
            }
            val source = photo.takeIf { thumb }
            scope.launch {
                try {
                    val id = withContext(Dispatchers.IO) {
                        entry.thumbnail = source?.thumbnail()
                        StudioDatabase.open(context).insert(entry)
                    }
                    saved(id)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { error = true }
                finally { busy = false }
            }
        }, Modifier.fillMaxWidth().heightIn(min = 50.dp), enabled = !busy && title.isNotBlank() && (template.joints.isNotEmpty() || template.outline.isNotEmpty() || template.details.hasGeometry || thumb)) { Text("保存") }
    }
}

@Composable internal fun LibraryPanel(close: () -> Unit, importPhoto: () -> Unit, apply: (Template, Bitmap?, Long) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf(emptyList<StudioDatabase.Entry>()) }
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("全部") }
    var confirm by remember { mutableStateOf<Long?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    fun access(task: StudioDatabase.Library.() -> Triple<Template, Bitmap?, Long>?) {
        if (busy) return
        busy = true
        error = false
        scope.launch {
            try {
                val (result, list) = withContext(Dispatchers.IO) {
                    val store = StudioDatabase.open(context)
                    val result = store.task()
                    result to if (result == null) store.list() else emptyList()
                }
                if (result != null) apply(result.first, result.second, result.third) else {
                    entries = list
                    if (list.isEmpty()) {
                        query = ""
                        category = "全部"
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = true }
            finally { busy = false }
        }
    }
    LaunchedEffect(Unit) { access { null } }
    fun show(name: String, type: String, favorite: Boolean) = name.contains(query.trim(), true) &&
        (category == "全部" || category == type || (category == "收藏" && favorite))
    val prefs = remember { context.getSharedPreferences("pose-favorites", 0) }
    var stars by remember { mutableStateOf(prefs.getStringSet("ids", null).orEmpty().toSet()) }
    val examples = poseCatalog.values.filter { show(it.name, it.category, it.id.toString() in stars) }
    val matches = entries.filter { show(it.title,it.category,it.favorite) }
    Sheet("模板库", close, secondary = {
        if (entries.isNotEmpty()) TextButton({ confirm = 0L }) { Text("清空自定义") }
    }) { modifier ->
        LazyColumn(modifier) {
            item {
                Button(importPhoto,Modifier.fillMaxWidth().heightIn(min = 50.dp),enabled = !busy) {
                    Glyph(Mark.PHOTO,Color.Black,20.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("导入单人参考照")
                }
                Note("选择关节清晰的单人照片，仅在本机分析。")
                OutlinedTextField(query,{ query = it },Modifier.fillMaxWidth(),shape = panelShape,
                    label = { Text("搜索名称") },singleLine = true)
                Categories(category,listOf("全部","收藏") + categories.filter { it != "配方" || entries.any { row -> row.category == it } }) { category = it }
                if (error) Text("模板读取或写入失败，请检查版本和剩余空间。")
            }
            if (examples.isEmpty() && matches.isEmpty() && !busy) item { Note("没有符合条件的模板") }
            items(examples, key = { it.id }) { example ->
                val id = example.id.toString()
                val starred = id in stars
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth().clip(panelShape).background(card)
                    .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).clickable(enabled = !busy) { apply(example.pose, null, example.id) }
                        .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        PoseSymbol(example.pose)
                        Spacer(Modifier.width(12.dp))
                        Text(example.name, fontWeight = FontWeight.SemiBold)
                    }
                    TextButton({
                        stars = if (starred) stars - id else stars + id
                        prefs.edit().putStringSet("ids", stars).apply()
                    }) { Text(if (starred) "取消收藏" else "收藏") }
                }
            }
            items(matches, key = { it.id }) { row ->
                Spacer(Modifier.height(8.dp))
                Group {
                    LinkRow(Mark.POSE,row.title,row.category,enabled = !busy) {
                        access {
                            val record = checkNotNull(load(row.id))
                            Triple(Template.decode(record.version, record.geometry), record.thumbnail?.let {
                                checkNotNull(BitmapFactory.decodeByteArray(it,0,it.size))
                            },record.id)
                        }
                    }
                    HorizontalDivider()
                    Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton({ access { toggle(row.id); null } },enabled = !busy) {
                            Text(if (row.favorite) "取消收藏" else "收藏")
                        }
                        TextButton({ confirm = row.id },enabled = !busy) {
                            Text("删除",color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
            if (entries.isEmpty() && !busy && !error) item { Note("保存的模板会显示在这里。") }
        }
    }
    confirm?.let { id ->
        AlertDialog(onDismissRequest = { confirm = null },
            title = { Text(if (id == 0L) "清空全部自定义模板和小图？" else "删除该模板和小图？") },
            dismissButton = { TextButton({ confirm = null }) { Text("取消") } },
            confirmButton = { Button({
                confirm = null
                access { if (id == 0L) clear() else remove(id); null }
            }, enabled = !busy) { Text("确认删除") } })
    }
}

internal fun Double.pretty() = String.format(Locale.ROOT, "%.2f", this)

@Composable internal fun GearPanel(
    profiles: List<Gear>, active: Gear, calibration: PhoneCalibration?, camera: String, horizontal: Boolean,
    close: () -> Unit, save: (List<Gear>, Gear, PhoneCalibration?) -> Unit
) {
    var selected by remember { mutableStateOf(active) }
    // 手机标定独立于所选模拟器材。只改器材时保留标定精度和原始方向。
    var angle by remember { mutableStateOf(calibration?.degrees?.pretty().orEmpty()) }
    var measuredWide by remember { mutableStateOf(calibration?.landscape ?: horizontal) }
    var edited by remember { mutableStateOf(false) }
    var span by remember { mutableStateOf("") }
    var distance by remember { mutableStateOf("") }
    fun setAngle(value: String) {
        angle = value
        measuredWide = horizontal
        edited = true
    }
    Panel("镜头与标定", close) {
        if (profiles.size > 1 || selected !in profiles) Strip { profiles.forEach { item ->
            Segment(item.name,selected == item) { selected = item }
        } }
        key(selected) {
            val labels = listOf("名称", "传感器宽 mm", "传感器高 mm", "实际焦距 mm", "最大光圈 f/",
                "画幅裁切倍数", "拍摄光圈 f/", "弥散圈 mm", "拍摄距离 m（选填）", "测光 EV100（选填）")
            val values = remember { listOf(selected.name, selected.width, selected.height, selected.focal,
                selected.fastest, selected.crop, selected.aperture, selected.coc, selected.distance,
                selected.ev).map { it?.toString().orEmpty() }.toMutableStateList() }
            var portrait by remember { mutableStateOf(selected.portrait) }
            var moving by remember { mutableStateOf(selected.moving) }
            lateinit var gear: Gear
            val valid = runCatching {
                gear = Gear(values[0].trim(), values[1].toDouble(), values[2].toDouble(), values[3].toDouble(),
                    values[4].toDouble(), values[5].toDouble(), portrait, values[6].toDouble(), values[7].toDouble(),
                    values[8].takeIf { it.isNotBlank() }?.toDouble(), values[9].takeIf { it.isNotBlank() }?.toDouble(), moving)
            }.isSuccess
            var page by remember { mutableIntStateOf(0) }
            var confirm by remember { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement = Arrangement.SpaceEvenly) {
                listOf("器材","标定","景深与曝光").forEachIndexed { index,label ->
                    Segment(label,index == page) { page = index }
                }
            }
            @Composable fun field(i: Int, modifier: Modifier = Modifier) {
                OutlinedTextField(values[i],{ values[i] = it.take(32) },modifier,shape = RoundedCornerShape(14.dp),
                    label = { Text(labels[i]) },singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = if (i in 1..8) KeyboardType.Decimal else KeyboardType.Text))
            }
            when(page) {
                0 -> {
                    SectionLabel("传感器预设")
                    Column(Modifier.fillMaxWidth().background(card,panelShape)) {
                        val screen = LocalConfiguration.current
                        val columns = if (screen.screenWidthDp < 360 || screen.fontScale > 1.25f) 2 else 4
                        for (group in SensorFormat.entries.chunked(columns)) Row(Modifier.fillMaxWidth()) {
                            for (sensor in group) Segment(sensor.label,
                                values[1].toDoubleOrNull() == sensor.width && values[2].toDoubleOrNull() == sensor.height,
                                Modifier.weight(1f)) {
                                values[1] = sensor.width.toString(); values[2] = sensor.height.toString()
                                values[0] = "${sensor.label} · ${values[3].take(12)} mm"
                            }
                        }
                    }
                    field(0,Modifier.fillMaxWidth())
                    for (i in listOf(1,3)) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        field(i,Modifier.weight(1f));field(i+1,Modifier.weight(1f))
                    }
                    Group { Choice("目标相机竖构图",portrait) { portrait = it } }
                    Note("修改名称可另存器材。焦距请填镜头标注的实际值。")
                }
                1 -> {
                    val direction = if (measuredWide) "横持" else "竖持"
                    SectionLabel("$camera · $direction 4:3 基准")
                    Note("请用 1× 和默认 4:3 画幅正对平面，让已知宽度填满预览横向。宽度与距离用同一单位。")
                    Note("换画幅或转屏后自动换算有效视场，保留这里的原始读数。")
                    val keys = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(span,{ span = it },Modifier.weight(1f),label = { Text("平面宽度") },
                            keyboardOptions = keys,singleLine = true,shape = panelShape)
                        OutlinedTextField(distance,{ distance = it },Modifier.weight(1f),label = { Text("手机到平面距离") },
                            keyboardOptions = keys,singleLine = true,shape = panelShape)
                    }
                    val w = span.toDoubleOrNull() ?: 0.0
                    val d = distance.toDoubleOrNull() ?: 0.0
                    TextButton({ setAngle(fov(w,d).pretty()) },enabled = w.isFinite() && d.isFinite() && w > 0 && d > 0) { Text("计算手机视场") }
                    OutlinedTextField(angle,::setAngle,Modifier.fillMaxWidth(),label = { Text("手机水平视场 °（留空取消）") },
                        keyboardOptions = keys,singleLine = true,shape = panelShape)
                }
                else -> {
                    for (i in listOf(5,7)) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        field(i,Modifier.weight(1f));field(i+1,Modifier.weight(1f))
                    }
                    field(9,Modifier.fillMaxWidth())
                    Group { Choice("运动主体",moving) { moving = it } }
                    if (valid) {
                        val d = gear.depth()
                        Text("超焦距 ${d.hyperfocal.pretty()} m")
                        Text(if (d.near == null) "填入拍摄距离可计算景深" else
                            "清晰范围约 ${d.near.pretty()} m 至 ${d.far?.let { it.pretty()+" m" } ?: "无穷远"}")
                        Note(gear.exposure()+" · 参数仅供参考")
                    }
                }
            }
            val angleValid = angle.isBlank() || angle.toDoubleOrNull()?.let { it in 1.0..175.0 } == true
            if (!valid) Text("请检查器材数值、拍摄距离和光圈范围",color = MaterialTheme.colorScheme.error)
            else if (!angleValid) Text("请在标定中输入 1° 至 175° 的视场",color = MaterialTheme.colorScheme.error)
            else Note("目标视场 ${gear.horizontal.pretty()}° × ${gear.vertical.pretty()}°")
            Button({
                val measured = if (edited) angle.toDoubleOrNull()?.let { PhoneCalibration(it,measuredWide) } else calibration
                save(profiles.filterNot { it.name == gear.name } + gear,gear,measured)
            },
                Modifier.fillMaxWidth().heightIn(min = 50.dp),enabled = valid && angleValid) { Text("保存并预览") }
            if (page == 0 && selected in profiles && profiles.size > 1)
                TextButton({ confirm = true }) { Text("删除当前器材",color = MaterialTheme.colorScheme.error) }
            if (confirm) ConfirmRemoval("删除「${selected.name}」？",{ confirm = false }) {
                val rest = profiles - selected
                save(rest,rest.first(),calibration)
            }
        }
    }
}

@Composable internal fun ConfirmRemoval(title: String, cancel: () -> Unit, remove: () -> Unit) {
    AlertDialog(onDismissRequest = cancel,title = { Text(title) },
        dismissButton = { TextButton(cancel) { Text("取消") } },
        confirmButton = { TextButton(remove) { Text("确认删除",color = MaterialTheme.colorScheme.error) } })
}

@Composable private fun PoseSymbol(template: Template) {
    val current by rememberUpdatedState(template)
    Canvas(Modifier.size(56.dp,72.dp).background(ink,RoundedCornerShape(12.dp)).padding(5.dp)) {
        fun point(i: Int) = current.joints[i].let { androidx.compose.ui.geometry.Offset(it.x*size.width,it.y*size.height) }
        for ((a,b) in links) if (current.joints[a].confidence > .5f && current.joints[b].confidence > .5f) {
            drawLine(gold,point(a),point(b),1.5.dp.toPx())
            drawCircle(Color.White,1.55.dp.toPx(),point(b))
        }
        drawCircle(gold,3.4.dp.toPx(),point(0))
    }
}
