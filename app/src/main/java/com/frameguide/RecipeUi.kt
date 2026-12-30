package com.frameguide

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlin.math.roundToInt

private data class RecipeCatalog(
    val rows: List<StudioDatabase.RecipeRow>,
    val templates: Map<Long, String>
)

private data class Repair(val row: StudioDatabase.RecipeRow, val recipe: Recipe, val missing: MissingResource)

private fun Recipe.summary(colors: List<LutEntry>, templates: Map<Long,String>): String {
    val ratio = if (frame.ratio == PhotoRatio.CUSTOM) "${frame.width}×${frame.height}" else frame.ratio.label
    val style = when (mode) {
        Mode.FRAME -> framing.label
        Mode.POSE -> if (templateId == null) "当前姿势" else templates[templateId] ?: "缺少模板"
        else -> mode.label
    }
    val lut = if (lutId == null) "原色" else colors.find { it.id == lutId }?.let {
        "${it.name} ${(strength*100).roundToInt()}%"
    } ?: "缺少色表"
    val direction = if (frame.ratio == PhotoRatio.SQUARE || frame.ratio == PhotoRatio.FILL) "" else " · ${frame.direction.label}"
    val develop = if (tone == Develop()) "" else " · 后期"
    return "$ratio$direction · ${zoomRatio.zoomLabel()}× · $style · $lut$develop\n${gear.name}"
}

@Composable internal fun RecipePanel(
    studio: Studio, current: Recipe, colors: ColorState,
    close: () -> Unit, apply: (String, ReadyRecipe) -> Unit
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    // Read one snapshot in the owner. The dialog may be created while the IO result arrives.
    var catalog by remember { mutableStateOf<RecipeCatalog?>(null) }
    val currentCatalog = catalog
    val templates = currentCatalog?.templates ?: poseNames
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<StudioDatabase.RecipeRow?>(null) }
    var deleting by remember { mutableStateOf<StudioDatabase.RecipeRow?>(null) }
    var repair by remember { mutableStateOf<Repair?>(null) }

    fun runTask(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        note = ""
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { note = "操作失败，请检查存储空间或资源版本后重试" }
            finally { busy = false }
        }
    }

    suspend fun refresh() {
        catalog = withContext(Dispatchers.IO) {
            val dao = StudioDatabase.open(context)
            val poses = dao.list().mapNotNull { entry ->
                entry.recipeTemplate()?.let { entry.id to entry.title }
            }.toMap()
            RecipeCatalog(dao.recipes(), poseNames + poses)
        }
    }
    var retryLoad by remember { mutableIntStateOf(0) }
    LaunchedEffect(retryLoad) {
        note = ""
        try {
            colors.ensureLibrary()
            refresh()
        }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { note = "读取配方失败，请重试" }
    }

    fun activate(name: String, value: Recipe, row: StudioDatabase.RecipeRow? = null, fix: Boolean = false) {
        val available = colors.entries
        runTask {
            try {
                val ready = withContext(Dispatchers.IO) {
                    val db = StudioDatabase.database(context)
                    val resolved = resolveRecipe(value, db.library()) { id ->
                        available.find { it.id == id }?.let { LutStore(context).load(it) }
                    }
                    if (fix) storeRecipe(db,name,value,updateId = checkNotNull(row).id)
                    resolved
                }
                apply(name,ready)
            } catch (e: MissingResource) {
                if (row == null) note = "示例资源不可用，请重新打开色彩库"
                else repair = Repair(row,value,e)
            }
        }
    }

    val enabled = currentCatalog != null && !busy && !colors.busy && !studio.loading && !studio.saving
    if (saving) {
        val original = editing
        var title by remember(original) { mutableStateOf(original?.title.orEmpty()) }
        val needsTemplate = current.mode == Mode.POSE && current.templateId !in templates
        val canSave = current.mode != Mode.POSE || studio.template?.hasGeometry == true
        Panel(if (original == null) "新建摄影配方" else "更新摄影配方", { saving = false }, footer = {
            Button({
                val source = studio.template.takeIf { needsTemplate }
                val draft = if (needsTemplate) current.copy(templateId = null) else current
                val name = title.trim()
                saving = false
                runTask {
                    val result = withContext(Dispatchers.IO) {
                        storeRecipe(StudioDatabase.database(context),name,draft,source,original?.id)
                    }
                    if (needsTemplate) studio.templateId = result.templateId
                    refresh()
                    note = "已保存「$name」"
                }
            },Modifier.fillMaxWidth(), enabled = enabled && title.isNotBlank() && canSave) {
                Text(if (original != null) "确认替换" else if (needsTemplate && canSave) "保存姿势和配方" else "保存配方")
            }
        }) {
            if (original != null) Text("保存后会替换「${original.title}」的名称和拍摄设置。")
            OutlinedTextField(title,{ title = it.take(40) }, Modifier.fillMaxWidth(),
                singleLine = true, label = { Text("配方名称") })
            if (canSave) Text(current.summary(colors.entries,templates))
            Text(when {
                !canSave -> "纯图片参考不能用于配方。请换用带姿势或轮廓的模板，或切换到构图模式。"
                needsTemplate -> "同时将姿势、轮廓和检测到的手部、面部特征点及动作提示存入本机模板库，不保存照片。"
                else -> "仅在本机记录参数和资源引用，不附带参考照片。"
            })
        }
        return
    }

    if (repair == null) Sheet("摄影配方", close, canDismiss = !busy) { modifier ->
        Column(modifier) {
            if (note.isNotEmpty()) PanelStatus(note)
            if (currentCatalog == null) {
                if (note.isEmpty()) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Note("正在读取配方…")
                } else {
                    TextButton({ retryLoad++ }) { Text("重试") }
                }
                return@Column
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            // 每次组合使用同一份列表，避免首次数据库回调在测量中途改变项目总数。
            val savedRows = currentCatalog.rows
            LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Button({ editing = null; saving = true }, Modifier.fillMaxWidth(), enabled = enabled) {
                        Text("保存当前设置为配方")
                    }
                    Note("套用不会自动拍照，也不会更改相册保存方式。")
                }
                items(savedRows, key = { it.id }) { row ->
                    val recipe = remember(row.payload,row.version) { runCatching { Recipe.decode(row) }.getOrNull() }
                    Group {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(row.title, Modifier.weight(1f), color = lime)
                            Button({ recipe?.let { activate(row.title,it,row) } },
                                Modifier.semantics { contentDescription = "套用配方「${row.title}」" },
                                enabled = enabled && recipe != null) {
                                Text("套用")
                            }
                        }
                        Text(recipe?.summary(colors.entries,templates) ?: "版本不兼容或内容损坏",
                            style = MaterialTheme.typography.bodyMedium)
                        Strip {
                            val favorite = if (row.favorite) "取消收藏" else "收藏"
                            TextButton({ runTask {
                                withContext(Dispatchers.IO) { StudioDatabase.open(context).favoriteRecipe(row.id) }
                                refresh()
                            } },Modifier.namedAction("${favorite}配方「${row.title}」"),enabled = enabled) { Text(favorite) }
                            TextButton({ editing = row; saving = true },Modifier.namedAction("更新配方「${row.title}」"),
                                enabled = enabled && recipe != null) { Text("用当前设置更新") }
                            TextButton({ deleting = row },Modifier.namedAction("删除配方「${row.title}」"),
                                enabled = enabled) { Text("删除",color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
                item { SectionLabel("内置配方") }
                items(sampleRecipes) { (name,recipe) ->
                    Row(Modifier.fillMaxWidth().clip(panelShape).background(card)
                        .namedAction("套用配方「$name」")
                        .clickable(enabled = enabled,role = androidx.compose.ui.semantics.Role.Button) { activate(name,recipe) }.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Swatch(colors.entries.find { it.id == recipe.lutId })
                        Column(Modifier.weight(1f)) {
                            Text(name,fontWeight = FontWeight.SemiBold)
                            Text(recipe.summary(colors.entries,templates),style = MaterialTheme.typography.bodySmall,color = secondaryText)
                        }
                        Glyph(Mark.RIGHT,secondaryText,16.dp)
                    }
                }
            }
        }
    }

    deleting?.let { row ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("删除「${row.title}」？") },
            text = { Text("保留模板、色表、器材和相册照片。") },
            dismissButton = { TextButton({ deleting = null }) { Text("取消") } },
            confirmButton = { Button({
                deleting = null
                runTask {
                    withContext(Dispatchers.IO) { StudioDatabase.open(context).deleteRecipe(row.id) }
                    refresh()
                }
            }) { Text("确认删除") } })
    }

    repair?.let { problem ->
        var replacement by remember(problem) { mutableStateOf(problem.recipe) }
        val missing = problem.missing
        val valid = (!missing.pose || replacement.templateId != problem.recipe.templateId) &&
            (!missing.color || replacement.lutId != problem.recipe.lutId)
        Panel("配方资源不可用",{ repair = null }, footer = {
            Button({
                repair = null
                activate(problem.row.title,replacement,problem.row,fix = true)
            },Modifier.fillMaxWidth(),enabled = valid && enabled) { Text("保存替换并套用") }
        }) {
            if (missing.pose) {
                Text("请选择替代姿势")
                Strip {
                    Segment("改用构图",replacement.templateId == null) { replacement = replacement.replaceTemplate(null) }
                    for ((id,name) in templates) if (id != problem.recipe.templateId) {
                        Segment(name,replacement.templateId == id) { replacement = replacement.replaceTemplate(id) }
                    }
                }
            }
            if (missing.color) {
                Text("请选择替代色彩")
                Strip {
                    Segment("原色",replacement.lutId == null) { replacement = replacement.copy(lutId = null) }
                    for (entry in colors.entries) if (entry.id != problem.recipe.lutId) {
                        Segment(entry.name,replacement.lutId == entry.id) { replacement = replacement.copy(lutId = entry.id) }
                    }
                }
            }
            TextButton({ repair = null },Modifier.fillMaxWidth()) { Text("取消") }
        }
    }
}
