package com.frameguide

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

/** 仅用于开发机。坐标已在同一预览中归一化，禁止在测试报告中打印用户样片和数组。 */
class ReplayTest {
    @Serializable
    private data class Sample(
        val target: List<Joint>, val live: List<Joint>, val expected: Advice,
        val aspect: Float = 1f, val level: Float? = null
    )

    private fun evaluate(samples: List<Sample>): Pair<Int, Int> {
        require(samples.isNotEmpty())
        var incorrect = 0
        var missed = 0
        samples.forEach { sample ->
            require(sample.aspect.isFinite() && sample.aspect > 0)
            require(sample.target.size == 33 && sample.live.size in listOf(0, 33))
            val actual = coach(sample.target, sample.live, sample.aspect, sample.level).advice
            if (actual != sample.expected) {
                if (actual == Advice.INSUFFICIENT) missed++ else incorrect++
            }
        }
        return incorrect to missed
    }

    @Test fun categoriesAndOptionalLocalReplay() {
        val pose = preset(false).joints
        val translated = pose.map { it.copy(x = it.x + .1f) }
        val arm = pose.toMutableList().also { it[15] = it[15].copy(y=.20f) }
        val hidden = pose.mapIndexed { i,p -> if (i in 13..16 || i in 25..26) p.copy(confidence=0f) else p }
        val controls = listOf(Sample(pose, pose, Advice.ALIGNED), Sample(pose, translated, Advice.CAMERA),
            Sample(pose, arm, Advice.POSE), Sample(pose, hidden, Advice.INSUFFICIENT))
        assertEquals(0 to 0, evaluate(controls))
        assertEquals(1 to 1, evaluate(listOf(Sample(pose, pose, Advice.POSE), Sample(pose, hidden, Advice.POSE))))
        val path = System.getenv("FRAMEGUIDE_REPLAY") ?: return
        val samples = Json.decodeFromString<List<Sample>>(File(path).readText())
        val (wrong, missed) = evaluate(samples)
        println("Replay: n=${samples.size}, incorrect=$wrong, missed=$missed, incorrectRate=${wrong.toDouble()/samples.size}")
    }
}
