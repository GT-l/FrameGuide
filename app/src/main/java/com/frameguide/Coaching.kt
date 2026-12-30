package com.frameguide

import kotlin.math.*

internal enum class Framing(val label: String) { THIRD("三分"), GOLDEN("黄金分割"), CENTER("中心"), SPACE("留白"), FREE("自由拍");

    val lines get() = when (this) {
        FREE -> emptyList()
        CENTER -> listOf(.5f)
        GOLDEN -> listOf(.38196602f, .618034f)
        THIRD, SPACE -> listOf(1f/3, 2f/3)
    }
}
internal enum class Advice { CAMERA, POSE, ALIGNED, INSUFFICIENT }
internal data class Tip(
    val text: String, val score: Int? = null, val details: String = "",
    val aligned: Boolean = false, val arrow: Pair<Joint, Joint>? = null,
    val advice: Advice = if (aligned) Advice.ALIGNED else Advice.INSUFFICIENT
)

private fun List<Joint>.visible(i: Int) = getOrNull(i)?.takeIf {
    it.confidence >= .6f && it.x in 0f..1f && it.y in 0f..1f
}
private fun Joint.mid(p: Joint) = Joint((x+p.x)/2, (y+p.y)/2)
private fun Joint.distance(p: Joint, aspect: Float) = hypot((x-p.x)*aspect, y-p.y)
private fun Joint.direction(to: Joint, aspect: Float) =
    if (abs(x-to.x)*aspect > abs(y-to.y)) {
        if (x > to.x) "向左" else "向右"
    } else if (y > to.y) "向上" else "向下"

private data class Body(val center: Joint, val length: Float)
private fun List<Joint>.body(aspect: Float): Body? {
    val shoulders = (visible(11) ?: return null).mid(visible(12) ?: return null)
    val hips = (visible(23) ?: return null).mid(visible(24) ?: return null)
    val length = shoulders.distance(hips, aspect)
    return if (length < .04f) null else Body(shoulders.mid(hips), length)
}

private fun List<Joint>.angle(a: Int, b: Int, c: Int, aspect: Float): Float? {
    val p = visible(a) ?: return null
    val q = visible(b) ?: return null
    val r = visible(c) ?: return null
    val denom = q.distance(p, aspect)*q.distance(r, aspect)
    if (denom < .0001f) return null
    val cos = ((p.x-q.x)*(r.x-q.x)*aspect*aspect + (p.y-q.y)*(r.y-q.y))/denom
    return acos(cos.coerceIn(-1f, 1f))
}

internal fun coach(target: List<Joint>, live: List<Joint>, aspect: Float, level: Float?): Tip {
    val t = target.body(aspect) ?: return Tip("请让参考图的双肩和髋部可见")
    val p = live.body(aspect) ?: return Tip("请露出双肩和髋部")
    val position = t.center.distance(p.center, aspect)/t.length
    val size = p.length/t.length
    val errors = mutableListOf<Triple<Int, Float, Joint>>()
    for (i in listOf(0,13,14,15,16,25,26,27,28)) {
        val a = target.visible(i) ?: continue
        val b = live.visible(i) ?: continue
        val expected = Joint(p.center.x + (a.x-t.center.x)*size, p.center.y + (a.y-t.center.y)*size)
        val pointError = b.distance(expected, aspect)/p.length
        val first = if (i < 15 || i in 25..26) i-2 else i-4
        val x = if (i == 0) null else target.angle(first, first+2, first+4, aspect)
        val y = if (i == 0) null else live.angle(first, first+2, first+4, aspect)
        val angleError = if (x != null && y != null) abs(x-y)/PI.toFloat() else 0f
        errors.add(Triple(i, max(pointError, angleError), expected))
    }
    val expectedCount = listOf(0,13,14,15,16,25,26,27,28).count { target.visible(it) != null }
    if (errors.size < 3 || errors.size * 3 < expectedCount * 2) return Tip("请露出更多关节")
    val worst = errors.maxBy { it.second }
    val scores = linkedMapOf("位置" to (1-position), "大小" to (1-abs(1-size)),
        "动作" to (1-errors.map { it.second }.average().toFloat()))
    if (level != null) scores["水平"] = 1-abs(level)/30
    val values = scores.mapValues { (100*it.value.coerceIn(0f,1f)).roundToInt() }
    val score = values.values.average().roundToInt()
    val detail = values.entries.joinToString("  ") { "${it.key} ${it.value}" }
    fun tip(text: String, arrow: Pair<Joint, Joint>? = null) = Tip(text, score, detail, arrow = arrow, advice = Advice.CAMERA)
    return when {
        position > .17f -> tip("摄影师 · 镜头${t.center.direction(p.center, aspect)}移", p.center to t.center)
        size !in .87f..1.13f -> tip(if (size < 1f) "摄影师 · 靠近一点" else "摄影师 · 后退一点")
        level != null && abs(level) > 5 -> tip("摄影师 · 调平手机")
        worst.second > .21f -> {
            val i = worst.first
            val part = when(i) {
                0 -> "头部"
                13,14 -> "肘"
                15,16 -> "手腕"
                25,26 -> "膝"
                else -> "脚踝"
            }
            val side = if (i == 0) "" else if (i%2 == 1) "左" else "右"
            tip("模特 · $side$part${live[i].direction(worst.third, aspect)}", live[i] to worst.third).copy(advice = Advice.POSE)
        }
        else -> Tip("可见关节已对齐", score, detail, true)
    }
}

internal fun composeTip(live: List<Joint>, mode: Framing, level: Float?): Tip {
    if (mode == Framing.FREE) return Tip("")
    val nose = live.visible(0) ?: return Tip("人脸入框后开始指导 · 也可直接拍")
    if (level != null && abs(level) > 5) return Tip("摄影师 · 调平手机")
    if (nose.y < .09f) return Tip("摄影师 · 镜头上抬，留出头顶")
    if (listOf(27,28).any { (live.visible(it)?.y ?: 0f) > .94f }) return Tip("摄影师 · 后退，留出脚下空间")
    val desired = when (mode) {
        Framing.FREE -> return Tip("")
        Framing.CENTER -> .5f
        Framing.THIRD, Framing.GOLDEN -> if (nose.x < .5f) mode.lines.first() else mode.lines.last()
        Framing.SPACE -> {
            val a = live.visible(7) ?: return Tip("朝向不清，请按网格留白")
            val b = live.visible(8) ?: return Tip("朝向不清，请按网格留白")
            val offset = nose.x - a.mid(b).x
            if (abs(offset) < .015f) return Tip("朝向不清，请按网格留白")
            if (offset > 0) 1f/3 else 2f/3
        }
    }
    if (abs(nose.x-desired) < .05f) return Tip("${mode.label}构图就绪", aligned = true)
    return Tip(if (nose.x > desired) "摄影师 · 向右取景" else "摄影师 · 向左取景",
        arrow = nose to nose.copy(x = desired))
}

// 方向变化持续 350 ms 才切换，提示切换后冷却 750 ms；关节丢失立即撤下箭头。
internal class TipFilter {
    private var candidate = ""
    private var since = 0L
    private var shown = ""
    private var changed = -1000L
    fun update(tip: Tip, now: Long, quiet: Boolean = false): Tip {
        if (tip.text.isEmpty() || (!quiet && tip.score == null && tip.arrow == null && !tip.aligned)) {
            candidate = ""; shown = ""; changed = -1000L
            return tip
        }
        if (tip.text != candidate) { candidate = tip.text; since = now }
        if (shown != candidate && now-since >= 350 && now-changed >= 750) {
            shown = candidate
            changed = now
        }
        return if (shown == candidate) tip else if (quiet) Tip("") else Tip("正在判断构图与姿势…")
    }
}

private val selfieAnchors = listOf(0, 11, 12, 23, 24)
private val requiredLimbs = mapOf(15 to "左手腕", 16 to "右手腕", 27 to "左脚踝", 28 to "右脚踝")

internal fun missingForSelfie(pose: List<Joint>, target: List<Joint>?): String? {
    if (selfieAnchors.any { pose.visible(it) == null }) return "自拍请露出脸、双肩和髋部"
    if (target != null) for ((index, name) in requiredLimbs) {
        if (target.visible(index) != null && pose.visible(index) == null) return "请让${name}入镜"
    }
    return null
}

internal class AutoShutter {
    private var anchor: List<Joint>? = null
    private var since = 0L
    private var coolUntil = 0L
    var remaining: Int? = null
        private set

    fun cancel() { anchor = null; remaining = null }

    // 仅由新帧调用。一次触发后 UI 关闭自动开关，用户主动开启才能再次拍摄。
    fun frame(pose: List<Joint>, eligible: Boolean, seconds: Int, now: Long): Boolean {
        val keys = selfieAnchors
        if (!eligible || now < coolUntil || seconds !in listOf(3,5) || keys.any { pose.visible(it) == null }) {
            cancel()
            return false
        }
        val old = anchor
        if (old == null || keys.any { old[it].distance(pose[it], 1f) > .035f }) {
            anchor = pose
            since = now
            remaining = null
            return false
        }
        val elapsed = now - since - 800
        if (elapsed < 0) return false
        if (elapsed < seconds * 1000L) {
            remaining = seconds - (elapsed/1000).toInt()
            return false
        }
        cancel()
        coolUntil = now + 3000
        return true
    }
}
