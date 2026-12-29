package com.frameguide

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

// 在组合期间读取强度与按压状态，保证仅滑动或按住也会重新提交参数。
@Composable internal fun BindGrade(state: ColorState, apply: (photo: Grade?, preview: Grade?) -> Unit) {
    val photo = state.grade
    val preview = state.preview
    SideEffect { apply(photo, preview) }
}

// 同一幅山湖小景使用色表实际转换过的色卡，绘制时不读取相机、照片或完整 LUT。
@Composable internal fun Swatch(entry: LutEntry?, modifier: Modifier = Modifier.size(58.dp,52.dp)) {
    val palette = remember(entry?.colors) {
        val rgb = entry?.colors?.takeIf { it.size == LutEntry.chart.size }
            ?: LutEntry.chart.map { it or (255 shl 24) }
        rgb.map { Color(it) }
    }
    // 色卡尺寸固定，换了色表也要重画，绘制里读状态。
    val current by rememberUpdatedState(palette)
    Canvas(modifier.clip(RoundedCornerShape(11.dp))) {
        val w = size.width; val h = size.height
        val p = current
        drawRect(Brush.verticalGradient(listOf(p[5],p[0],p[1]),endY = .64f*h))
        drawCircle(p[6],w*.112f,Offset(w*.68f,h*.38f))
        fun hill(c: Color, vararg points: Float) {
            val line = Path().apply {
                moveTo(0f,h)
                for (i in points.indices step 2) lineTo(points[i]*w,points[i+1]*h)
                lineTo(w,h);close()
            }
            drawPath(line,c)
        }
        hill(p[3],0f,.53f,.16f,.39f,.24f,.47f,.32f,.31f,.57f,.61f,.74f,.59f,1f,.48f)
        hill(p[5],0f,.62f,.21f,.52f,.39f,.61f,.65f,.57f,.92f,.4f,1f,.51f)
        drawRect(Brush.verticalGradient(listOf(p[1],p[0],p[5]),startY = .63f*h),
            Offset(0f,h*.63f),Size(w,.37f*h))
        repeat(7) {
            val y = h*(.66f+it*.034f)
            drawLine(p[6].copy(alpha=.75f),Offset(w*(.59f+.014f*it),y),Offset(w*(.75f-.01f*it),y),h*.013f)
        }
        hill(p[11],0f,.43f,.23f,.71f,.52f,.78f,.17f,.82f,.49f,1f,1f,1f)
    }
}

@Composable private fun StyleStrip(state: ColorState) {
    val entries = remember(state.entries) { state.entries.sortedByDescending { it.favorite } }
    val list = rememberLazyListState()
    LaunchedEffect(state.selected,entries) {
        val index = entries.indexOfFirst { it.id == state.selected }+1
        if (index == 0 || list.layoutInfo.visibleItemsInfo.none { it.index == index })
            list.animateScrollToItem((index-1).coerceAtLeast(0))
    }
    LazyRow(Modifier.fillMaxWidth(),state = list,horizontalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(horizontal = 6.dp)) {
        item("original") { StyleTile(null,state) }
        items(entries,key = {it.id}) { StyleTile(it,state) }
    }
}

@Composable private fun StrengthRow(state: ColorState, note: String?) {
    if (note != null) Note(note)
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp),verticalAlignment = Alignment.CenterVertically) {
        Text("${(state.strength*100).roundToInt()}%",color = gold,fontSize = 14.sp)
        Slider(state.strength,{ state.strength = it },Modifier.weight(1f).padding(horizontal = 8.dp)
            .semantics { contentDescription = "调色强度" })
        Text(if (state.comparing) "原色预览" else "按住对比",
            Modifier.background(Color(0xff37383c),RoundedCornerShape(16.dp))
                .semantics { onClick("切换原色对比") { state.comparing = !state.comparing; true } }
                .pointerInput(state) {
                    detectTapGestures(onPress = {
                        state.comparing = true
                        try { tryAwaitRelease() } finally { state.comparing = false }
                    })
                }.padding(12.dp),color = Color.White,fontSize = 13.sp)
    }
}

/** 录像页的色彩条：风格、强度与原色对比，不含参考配色与导入。 */
@Composable internal fun VideoColorBar(state: ColorState, done: () -> Unit) {
    DisposableEffect(state) { onDispose { state.comparing = false } }
    if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    StyleStrip(state)
    if (state.selected != null) StrengthRow(state,null)
    Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.End) {
        TextButton(done) { Text("完成") }
    }
}

@Composable private fun StyleTile(entry: LutEntry?, state: ColorState) {
    val chosen = entry?.id == state.selected
    val stroke by animateColorAsState(if (chosen) gold else Color.Transparent,tween(175),label = "filmstrip")
    Column(Modifier.width(66.dp).selectable(chosen,enabled = !state.busy,role = Role.RadioButton) {
        if (entry == null) state.reset() else state.select(entry)
    },horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.border(2.dp,stroke,RoundedCornerShape(14.dp)).padding(4.dp)) { Swatch(entry) }
        Text(entry?.name ?: "原色",color = if (chosen) gold else Color.White,style = MaterialTheme.typography.labelMedium,
            maxLines = 1,overflow = TextOverflow.Ellipsis)
    }
}

@Composable internal fun ColorBar(state: ColorState, output: PhotoOutput, pick: () -> Unit, studio: Studio, done: () -> Unit) {
    DisposableEffect(state) { onDispose { state.comparing = false } }
    if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (state.target != null) {
        Text(if (studio.ready) "对准要拍的场景，再点匹配" else "请先开启相机", color = gold)
        Strip {
            Button({ studio.session?.let { state.match(it,studio.shot.geometry) } },
                enabled = studio.ready && !state.busy) { Text("匹配当前画面") }
            TextButton(state::cancelMatch,enabled = !state.busy) { Text("取消配色") }
        }
        return
    }
    StyleStrip(state)
    if (state.selected != null) {
        StrengthRow(state,if (output == PhotoOutput.ORIGINAL) "仅保存原图，调色只用于预览" else null)
    }
    Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),horizontalArrangement = Arrangement.SpaceEvenly) {
            TextButton({ state.choosingReference = true },enabled = !state.busy) { Text("参考配色") }
            TextButton(pick,enabled = !state.busy) { Text("导入 LUT") }
            TextButton({ state.managing = true },enabled = !state.busy) { Text("管理") }
        }
        TextButton(done) { Text("完成") }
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
                TextButton({ state.select(entry); state.managing = false }, enabled = !state.busy) { Text("应用") }
            }
            Strip {
                TextButton({ state.update(entry.copy(favorite = !entry.favorite)) }, enabled = !state.busy) {
                    Text(if (entry.favorite) "取消收藏" else "加入收藏")
                }
                if (!entry.builtIn) {
                    TextButton({ editing = entry }, enabled = !state.busy) { Text("编辑") }
                    TextButton({ deleting = entry }, enabled = !state.busy) { Text("删除") }
                }
            }
            }
        }
    }
    editing?.let { entry ->
        var name by remember { mutableStateOf(entry.name) }
        var group by remember { mutableStateOf(entry.category) }
        Panel("编辑色彩",{ editing = null }) {
            OutlinedTextField(name,{ name = it.take(48) },Modifier.fillMaxWidth(),label = { Text("名称") },singleLine = true)
            OutlinedTextField(group,{ group = it.take(20) },Modifier.fillMaxWidth(),label = { Text("分类") },singleLine = true)
            Button({
                state.update(entry.copy(name = name.trim(),category = group.trim()))
                category = null
                editing = null
            },Modifier.fillMaxWidth(),enabled = name.isNotBlank() && group.isNotBlank()) { Text("保存") }
        }
    }
    deleting?.let { entry ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("删除「${entry.name}」？") },
            text = { Text("仅删除应用内的副本，导入来源和已拍照片会保留。") },
            confirmButton = { TextButton({ state.remove(entry); deleting = null; category = null }) { Text("确认删除") } },
            dismissButton = { TextButton({ deleting = null }) { Text("取消") } })
    }
}
