package com.frameguide

import org.junit.Assert.*
import org.junit.Test

class GuideTest {
    private val pose=List(33){Joint(.25f,.5f)}
    @Test fun empty() = assertEquals("请让人物进入画面",hint(pose,emptyList()))
    @Test fun aligned() = assertTrue(hint(pose,pose).contains("对齐"))
    @Test fun hidden() = assertTrue(hint(pose,pose.map{it.copy(confidence=.1f)}).contains("露出"))
    @Test fun narrow() = assertEquals(.375f,project(pose.first(),.5f,false,1f,0f,0f).x)
    @Test fun mirrored() = assertEquals(.75f,project(pose.first(),1f,true,1f,0f,0f).x)
    @Test fun movement() = assertTrue(hint(pose,pose.map{it.copy(x=.6f)}).contains("向左"))
}
