package com.frameguide

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.concurrent.Callable

internal const val STANDING = -1L
internal const val SITTING = -2L
internal const val RECIPE_FORMAT = 1
private val recipeJson = Json { encodeDefaults = true }

/** 只引用模板和色表。保存选项、相机权限、倒数、参考照片及设备标定不随配方切换。 */
@Serializable
internal data class Recipe(
    val frame: FrameSettings,
    val mode: Mode,
    val framing: Framing,
    val gear: Gear,
    val lutId: String? = null,
    val strength: Float = 1f,
    val templateId: Long? = null,
    val place: Placement = Placement(),
    val layer: Layer = Layer.BONES,
    val zoomRatio: Float = 1f,
    val tone: Develop = Develop()
) {
    init {
        require(zoomRatio.isFinite() && zoomRatio > 0)
        require(strength in 0f..1f && (lutId == null || lutId.length in 1..64))
        require(frame.output == PhotoOutput.CROP)
        require(templateId == null || (mode == Mode.POSE && (templateId > 0 || templateId in poseCatalog)))
        require(layer != Layer.PHOTO)
        require(place.dx in -0.8f..0.8f && place.dy in -0.8f..0.8f &&
            place.zoom in .25f..3f && place.opacity in .1f..1f)
    }

    fun encode(): String {
        require(mode != Mode.POSE || templateId != null)
        return recipeJson.encodeToString(this)
    }

    fun frameFor(current: FrameSettings) = frame.copy(output = current.output)

    fun replaceTemplate(id: Long?) = copy(
        templateId = id, mode = if (id == null) Mode.FRAME else Mode.POSE,
        place = Placement(), layer = Layer.BONES
    )

    companion object {
        fun decode(row: StudioDatabase.RecipeRow): Recipe {
            require(row.version == RECIPE_FORMAT)
            val value = recipeJson.decodeFromString<Recipe>(row.payload)
            require(value.mode != Mode.POSE || value.templateId != null)
            return value
        }

        fun capture(studio: Studio, frame: FrameSettings, gear: Gear, colors: ColorState): Recipe {
            val pose = studio.mode == Mode.POSE
            val layer = if (pose && studio.layer == Layer.OUTLINE) Layer.OUTLINE else Layer.BONES
            return Recipe(frame.copy(output = PhotoOutput.CROP), studio.mode, studio.framing, gear,
                colors.selected, if (colors.selected == null) 1f else colors.strength,
                studio.templateId.takeIf { pose }, studio.template?.place?.takeIf { pose } ?: Placement(), layer, studio.zoom.ratio, colors.tone)
        }
    }
}

internal data class ReadyRecipe(val recipe: Recipe, val template: Template?, val lut: CubeLut?) {
    fun applyTo(studio: Studio, colors: ColorState) {
        studio.load(template, null, recipe.templateId)
        studio.framing = recipe.framing
        if (recipe.mode != Mode.POSE) studio.select(recipe.mode)
        else if (recipe.layer == Layer.OUTLINE && !template?.outline.isNullOrEmpty()) studio.layer = Layer.OUTLINE
        else if (!template?.joints.isNullOrEmpty()) studio.layer = Layer.BONES
        studio.zoom.restore(recipe.zoomRatio)
        colors.applyRecipe(this)
    }
}

internal class MissingResource(val pose: Boolean, val color: Boolean) : Exception()

// 配方不加载小图。保存、替换和套用必须都能仅凭模板数据重建叠加层。
internal val Template.hasGeometry: Boolean
    get() = joints.isNotEmpty() || outline.isNotEmpty() || details.hasGeometry

internal fun StudioDatabase.Entry.recipeTemplate(): Template? = try {
    Template.decode(version, geometry).takeIf { it.hasGeometry }
} catch (_: IllegalArgumentException) {
    null
}

internal fun resolveRecipe(
    recipe: Recipe, dao: StudioDatabase.Library, loadLut: (String) -> CubeLut?
): ReadyRecipe {
    val template = when (val id = recipe.templateId) {
        null -> null
        in poseCatalog -> poseCatalog[id]?.pose
        else -> dao.withoutPhoto(id)?.recipeTemplate()
    }?.copy(place = recipe.place)
    val lut = recipe.lutId?.let { id ->
        try { loadLut(id) } catch (_: java.io.IOException) { null }
        catch (_: IllegalArgumentException) { null }
        catch (_: IllegalStateException) { null }
    }
    val missingPose = recipe.mode == Mode.POSE && template == null
    val missingColor = recipe.lutId != null && lut == null
    if (missingPose || missingColor) throw MissingResource(missingPose, missingColor)
    return ReadyRecipe(recipe,template,lut)
}

/** 未入库的姿势和配方必须同时写入或同时回滚。 */
internal fun storeRecipe(
    db: StudioDatabase, title: String, recipe: Recipe,
    newTemplate: Template? = null, updateId: Long? = null
): Recipe = db.runInTransaction(Callable {
    val name = title.trim()
    require(name.length in 1..40)
    val dao = db.library()
    val data = if (newTemplate == null) recipe else {
        require(recipe.templateId == null && recipe.mode == Mode.POSE)
        require(newTemplate.hasGeometry)
        val id = dao.insert(StudioDatabase.Entry().apply {
            this.title = name
            category = "配方"
            created = System.currentTimeMillis()
            version = 1
            geometry = newTemplate.encode()
        })
        recipe.copy(templateId = id)
    }
    if (recipe.templateId != null && recipe.templateId > 0) {
        checkNotNull(dao.withoutPhoto(recipe.templateId)?.recipeTemplate())
    }
    val encoded = data.encode()
    if (updateId == null) dao.addRecipe(StudioDatabase.RecipeRow().apply {
        this.title = name
        created = System.currentTimeMillis()
        version = RECIPE_FORMAT
        payload = encoded
    }) else {
        require(updateId > 0)
        check(dao.editRecipe(updateId,name,RECIPE_FORMAT,encoded) == 1)
    }
    data
})

internal val sampleRecipes by lazy {
    val base = Recipe(FrameSettings(), Mode.FRAME, Framing.THIRD, Gear())
    listOf(
        "清透人像" to base.copy(mode = Mode.POSE, templateId = STANDING,
            frame = base.frame.select(PhotoRatio.SOCIAL), lutId = "clear", strength = .65f),
        "电影宽幅" to base.copy(frame = base.frame.select(PhotoRatio.CINEMA).copy(direction = FrameDirection.HORIZONTAL),
            gear = Gear("全画幅 · 50 mm",36.0,24.0,50.0,portrait = false), lutId = "cinema", strength = .7f),
        "黑白方形" to base.copy(frame = base.frame.select(PhotoRatio.SQUARE), framing = Framing.CENTER,
            gear = Gear("6×6 · 80 mm",56.0,56.0,80.0), lutId = "mono")
    )
}
