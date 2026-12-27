package com.frameguide

import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
    title: String,
    dismiss: () -> Unit,
    secondary: @Composable () -> Unit = {},
    body: @Composable (Modifier) -> Unit
) {
    Dialog(dismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 540.dp).fillMaxWidth(.95f).fillMaxHeight(.88f),
            shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp) {
            Column(Modifier.padding(18.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(12.dp))
                body(Modifier.weight(1f).fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    secondary()
                    TextButton(dismiss) { Text("关闭") }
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
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked, null)
    }
}

@Composable private fun Categories(value: String, options: List<String>, select: (String) -> Unit) {
    Strip { options.forEach { FilterChip(value == it, { select(it) }, { Text(it) }) } }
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
        OutlinedTextField(title, { title = it.take(40) }, label = { Text("模板名称") }, singleLine = true)
        Categories(category, categories) { category = it }
        Text("仅在本机保存姿势、轮廓和编辑参数。删除模板会同时删除小图。")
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
        }, enabled = !busy && title.isNotBlank() && (template.joints.isNotEmpty() || thumb)) { Text("保存") }
    }
}

@Composable internal fun LibraryPanel(close: () -> Unit, recipes: () -> Unit, apply: (Template, Bitmap?, Long) -> Unit) {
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
                if (result != null) apply(result.first, result.second, result.third) else entries = list
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = true }
            finally { busy = false }
        }
    }
    LaunchedEffect(Unit) { access { null } }
    fun show(name: String, type: String, favorite: Boolean) = name.contains(query.trim(), true) &&
        (category == "全部" || category == type || (category == "收藏" && favorite))
    Sheet("模板库", close, secondary = {
        if (entries.isNotEmpty()) TextButton({ confirm = 0L }) { Text("清空自定义") }
    }) { modifier ->
        LazyColumn(modifier) {
            item {
                OutlinedTextField(query, { query = it }, label = { Text("搜索名称") }, singleLine = true)
                TextButton(recipes, enabled = !busy) { Text("摄影配方") }
                Categories(category, listOf("全部","收藏") + categories) { category = it }
                if (error) Text("模板读取或写入失败，请检查版本和剩余空间。")
            }
            items(listOf("自然站姿" to "站姿", "放松坐姿" to "坐姿").filter { show(it.first,it.second,false) }) {
                OutlinedButton({ apply(preset(it.second == "坐姿"), null, if (it.second == "坐姿") SITTING else STANDING) }, Modifier.fillMaxWidth()) {
                    Text("示例 · ${it.first}")
                }
            }
            items(entries.filter { show(it.title, it.category, it.favorite) }, key = { it.id }) { row ->
                HorizontalDivider()
                TextButton({ access {
                    val record = checkNotNull(load(row.id))
                    Triple(Template.decode(record.version, record.geometry), record.thumbnail?.let {
                        checkNotNull(BitmapFactory.decodeByteArray(it, 0, it.size))
                    }, record.id)
                } }, enabled = !busy) { Text("${row.category} · ${row.title}  套用") }
                Strip {
                    TextButton({ access { toggle(row.id); null } }) { Text(if (row.favorite) "取消收藏" else "收藏") }
                    TextButton({ confirm = row.id }) { Text("删除") }
                }
            }
            if (entries.isEmpty() && !busy && !error) item { Text("尚未保存自定义模板") }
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
    profiles: List<Gear>, active: Gear, calibration: Double?, camera: String,
    close: () -> Unit, save: (List<Gear>, Gear, Double?) -> Unit
) {
    var selected by remember { mutableStateOf(active) }
    Panel("镜头与标定", close) {
        Strip { profiles.forEach { item ->
            FilterChip(selected == item, { selected = item }, { Text(item.name) })
        } }
        key(selected) {
            val labels = listOf("名称", "传感器宽 mm", "传感器高 mm", "实际焦距 mm", "最大光圈 f/",
                "画幅裁切倍数", "拍摄光圈 f/", "弥散圈 mm", "拍摄距离 m（选填）", "测光 EV100（选填）")
            val values = remember { listOf(selected.name, selected.width, selected.height, selected.focal,
                selected.fastest, selected.crop, selected.aperture, selected.coc, selected.distance,
                selected.ev).map { it?.toString().orEmpty() }.toMutableStateList() }
            var portrait by remember { mutableStateOf(selected.portrait) }
            var moving by remember { mutableStateOf(selected.moving) }
            var angle by remember { mutableStateOf(calibration?.pretty().orEmpty()) }
            var span by remember { mutableStateOf("") }
            var distance by remember { mutableStateOf("") }
            lateinit var gear: Gear
            val valid = runCatching {
                gear = Gear(values[0].trim(), values[1].toDouble(), values[2].toDouble(), values[3].toDouble(),
                    values[4].toDouble(), values[5].toDouble(), portrait, values[6].toDouble(), values[7].toDouble(),
                    values[8].takeIf { it.isNotBlank() }?.toDouble(), values[9].takeIf { it.isNotBlank() }?.toDouble(), moving)
            }.isSuccess
            Text("编辑当前器材，修改名称可另存。焦距使用镜头标注的实际值。")
            Text("传感器预设 · 选择后仍可编辑尺寸和名称")
            Strip {
                for (sensor in SensorFormat.entries) {
                    FilterChip(values[1].toDoubleOrNull() == sensor.width && values[2].toDoubleOrNull() == sensor.height, {
                        values[1] = sensor.width.toString()
                        values[2] = sensor.height.toString()
                        values[0] = "${sensor.label} · ${values[3].take(12)} mm"
                    }, { Text(sensor.label) })
                }
            }
            labels.forEachIndexed { i, label ->
                OutlinedTextField(values[i], { values[i] = it.take(32) }, label = { Text(label) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = if (i in 1..8) KeyboardType.Decimal else KeyboardType.Text))
            }
            Choice("目标相机竖构图", portrait) { portrait = it }
            Choice("运动主体", moving) { moving = it }
            if (valid) {
                val d = gear.depth()
                Text("目标视场 ${gear.horizontal.pretty()}° × ${gear.vertical.pretty()}°\n超焦距 ${d.hyperfocal.pretty()} m")
                Text(if (d.near == null) "缺少拍摄距离，无法计算景深" else
                    "清晰范围约 ${d.near.pretty()} m 至 ${d.far?.let { it.pretty()+" m" } ?: "无穷远"}")
                Text(gear.exposure() + " · 参数仅供参考")
            } else Text("请检查数值、拍摄距离和光圈范围")
            HorizontalDivider()
            Text("$camera · 让已知宽度的平面刚好填满预览横向，保持镜头正对中心。两项用相同单位。")
            OutlinedTextField(span, { span = it }, label = { Text("平面宽度") }, singleLine = true)
            OutlinedTextField(distance, { distance = it }, label = { Text("手机到平面距离") }, singleLine = true)
            TextButton({
                val w = span.toDoubleOrNull() ?: 0.0
                val d = distance.toDoubleOrNull() ?: 0.0
                if (w > 0 && d > 0) angle = fov(w,d).pretty()
            }, enabled = (span.toDoubleOrNull() ?: 0.0) > 0 && (distance.toDoubleOrNull() ?: 0.0) > 0) { Text("计算手机视场") }
            OutlinedTextField(angle, { angle = it }, label = { Text("手机水平视场 °（留空取消）") }, singleLine = true)
            Button({
                save(profiles.filterNot { it.name == gear.name } + gear, gear, angle.toDoubleOrNull())
            }, enabled = valid && (angle.isBlank() || angle.toDoubleOrNull()?.let { it in 1.0..175.0 } == true)) {
                Text("保存并预览")
            }
            TextButton({
                val rest = profiles - selected
                save(rest, rest.first(), calibration)
            }, enabled = selected in profiles && profiles.size > 1) { Text("删除当前器材") }
        }
    }
}
