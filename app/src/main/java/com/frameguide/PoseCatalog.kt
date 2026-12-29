package com.frameguide

internal data class PoseExample(val id: Long, val name: String, val category: String, val pose: Template)

// 负数是永久配方引用。按画面右侧、左侧的顺序标肩、肘、腕和髋、膝、踝。
// 伸展与开合动作参考 Free Exercise DB 文字说明，坐标为本项目重绘，来源见 docs/CAPTURE.md。
private fun variation(
    seated: Boolean = false,
    raised: Boolean = false,
    edit: MutableList<Joint>.() -> Unit
): Template {
    val base = preset(seated)
    val joints = base.joints.map {
        if (raised && it.confidence > 0f) Joint(.5f + (it.x - .5f)*.82f, .17f + it.y*.82f) else it
    }.toMutableList()
    joints.edit()
    for (i in 0..1) {
        val foot = joints[27+i]
        joints[31+i] = foot.copy(x = foot.x + if (i == 0) .04f else -.04f, y = foot.y + .03f)
    }
    return base.copy(joints = joints)
}

private fun MutableList<Joint>.arms(ex: Float, ey: Float, wx: Float, wy: Float) {
    this[13] = Joint(ex, ey); this[14] = Joint(1-ex, ey)
    this[15] = Joint(wx, wy); this[16] = Joint(1-wx, wy)
}

internal val poseCatalog = listOf(
    PoseExample(STANDING, "自然站姿", "站姿", preset(false)),
    PoseExample(SITTING, "放松坐姿", "坐姿", preset(true)),
    PoseExample(-3, "双手叉腰", "站姿", variation { arms(.80f,.39f,.62f,.47f) }),
    PoseExample(-4, "单手挥手", "站姿", variation {
        this[13] = Joint(.81f,.32f); this[15] = Joint(.88f,.17f)
    }),
    PoseExample(-5, "交叉抱臂", "站姿", variation {
        this[13] = Joint(.68f,.41f); this[15] = Joint(.44f,.35f)
        this[14] = Joint(.32f,.41f); this[16] = Joint(.56f,.39f)
    }),
    PoseExample(-6, "交叉站立", "全身", variation {
        this[25] = Joint(.51f,.72f); this[27] = Joint(.41f,.91f)
        this[26] = Joint(.43f,.71f); this[28] = Joint(.54f,.91f)
        this[14] = Joint(.21f,.37f); this[16] = Joint(.38f,.46f)
    }),
    PoseExample(-7, "向上伸展", "全身", variation(raised = true) { arms(.60f,.23f,.51f,.10f) }),
    PoseExample(-8, "星形舒展", "全身", variation(raised = true) {
        arms(.78f,.28f,.93f,.20f)
        this[25] = Joint(.68f,.74f); this[26] = Joint(.32f,.74f)
        this[27] = Joint(.79f,.89f); this[28] = Joint(.21f,.89f)
    }),
    PoseExample(-9, "单手扶头", "站姿", variation {
        this[13] = Joint(.81f,.17f); this[15] = Joint(.60f,.10f)
        this[14] = Joint(.20f,.39f); this[16] = Joint(.38f,.46f)
    }),
    PoseExample(-10, "坐姿伸展", "坐姿", variation(seated = true) {
        this[13] = Joint(.80f,.16f); this[15] = Joint(.59f,.10f)
        this[14] = Joint(.28f,.40f); this[16] = Joint(.21f,.54f)
        this[25] = Joint(.79f,.60f); this[26] = Joint(.21f,.60f)
        this[27] = Joint(.55f,.68f); this[28] = Joint(.45f,.68f)
    }),
    PoseExample(-11, "坐姿托腮", "坐姿", variation(seated = true) {
        this[0] = Joint(.55f,.16f)
        this[13] = Joint(.75f,.34f); this[15] = Joint(.63f,.21f)
        this[16] = Joint(.51f,.54f)
    }),
    PoseExample(-12, "开合举臂", "全身", variation(raised = true) {
        arms(.72f,.24f,.61f,.10f)
        this[25] = Joint(.64f,.74f); this[26] = Joint(.36f,.74f)
        this[27] = Joint(.72f,.91f); this[28] = Joint(.28f,.91f)
    })
).associateBy { it.id }

internal val poseNames = poseCatalog.mapValues { it.value.name }
