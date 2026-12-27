package com.frameguide

import androidx.compose.foundation.*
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

@Composable private fun Swatch(entry: LutEntry) {
    Canvas(Modifier.size(40.dp,24.dp).clip(RoundedCornerShape(4.dp))) {
        val w = size.width/6
        val h = size.height/2
        for ((i, rgb) in entry.colors.withIndex()) {
            drawRect(Color(rgb), Offset(i%6*w, i/6*h), Size(w+1,h+1))
        }
    }
}

@Composable internal fun ColorBar(state: ColorState, output: PhotoOutput, pick: () -> Unit, studio: Studio) {
    DisposableEffect(state) { onDispose { state.comparing = false } }
    Box(Modifier.fillMaxWidth().height(4.dp)) {
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    if (state.target != null) {
        Text(if (studio.ready) "对准要拍的场景，再点匹配" else "请先开启相机", color = lime)
        Strip {
            Button({ studio.session?.let { state.match(it,studio.shot.geometry) } },
                enabled = studio.ready && !state.busy) { Text("匹配当前画面") }
            TextButton(state::cancelMatch,enabled = !state.busy) { Text("取消配色") }
        }
        return
    }
    if (state.selected != null) {
        if (output == PhotoOutput.ORIGINAL) Text("仅保存原图，调色只用于预览", color = lime)
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.widthIn(max = 86.dp)) {
                Text(state.name, style = MaterialTheme.typography.labelSmall, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text("${(state.strength*100).roundToInt()}%")
            }
            Slider(state.strength, { state.strength = it }, Modifier.weight(1f)
                .semantics { contentDescription = "调色强度" })
            Text(if (state.comparing) "原色预览" else "按住对比",
                Modifier.background(Color.DarkGray, RoundedCornerShape(16.dp))
                    .semantics {
                        onClick("切换原色对比") { state.comparing = !state.comparing; true }
                    }.pointerInput(state) {
                        detectTapGestures(onPress = {
                            state.comparing = true
                            try { tryAwaitRelease() } finally { state.comparing = false }
                        })
                    }.padding(12.dp))
        }
    }
    Strip {
        FilterChip(state.selected == null, state::reset, { Text("原色") }, enabled = !state.busy)
        TextButton({ state.choosingReference = true }, enabled = !state.busy) { Text("参考配色") }
        TextButton(pick, enabled = !state.busy) { Text("导入 LUT") }
        TextButton({ state.managing = true }, enabled = !state.busy) { Text("管理") }
        for (entry in state.entries.sortedByDescending { it.favorite }) {
            FilterChip(state.selected == entry.id, { state.select(entry) }, {
                Swatch(entry)
                Spacer(Modifier.width(6.dp))
                Text((if (entry.favorite) "★ " else "") + entry.name, maxLines = 1)
            }, enabled = !state.busy)
        }
    }
}

@Composable internal fun LutManager(state: ColorState, pick: () -> Unit) {
    var category by remember { mutableStateOf<String?>(null) }
    var favorites by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<LutEntry?>(null) }
    var editing by remember { mutableStateOf<LutEntry?>(null) }
    Panel("色彩库", { state.managing = false }) {
        Text("支持 SDR 3D .cube 文件，17、33 或 65 阶，最大 20 MiB。仅在本机保存。")
        Button(pick, enabled = !state.busy) { Text("导入 .cube 文件") }
        Strip {
            FilterChip(category == null && !favorites, { category = null; favorites = false }, { Text("全部") })
            FilterChip(favorites, { favorites = true; category = null }, { Text("收藏") })
            for (group in state.entries.map { it.category }.distinct()) {
                FilterChip(category == group, { category = group; favorites = false }, { Text(group) })
            }
        }
        val visible = state.entries.filter { (!favorites || it.favorite) && (category == null || it.category == category) }
        if (visible.isEmpty()) Text("当前分类为空")
        for (entry in visible) key(entry.id) {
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
            HorizontalDivider()
        }
    }
    editing?.let { entry ->
        var name by remember { mutableStateOf(entry.name) }
        var group by remember { mutableStateOf(entry.category) }
        AlertDialog(onDismissRequest = { editing = null }, title = { Text("编辑色彩") },
            text = { Column {
                OutlinedTextField(name, { name = it.take(48) }, label = { Text("名称") }, singleLine = true)
                OutlinedTextField(group, { group = it.take(20) }, label = { Text("分类") }, singleLine = true)
            } },
            confirmButton = { TextButton({
                state.update(entry.copy(name = name.trim(),category = group.trim()))
                category = null
                editing = null
            }, enabled = name.isNotBlank() && group.isNotBlank()) { Text("保存") } },
            dismissButton = { TextButton({ editing = null }) { Text("取消") } })
    }
    deleting?.let { entry ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("删除「${entry.name}」？") },
            text = { Text("仅删除应用内的副本，导入来源和已拍照片会保留。") },
            confirmButton = { TextButton({ state.remove(entry); deleting = null; category = null }) { Text("确认删除") } },
            dismissButton = { TextButton({ deleting = null }) { Text("取消") } })
    }
}
