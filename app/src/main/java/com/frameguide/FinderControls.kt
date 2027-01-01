package com.frameguide

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*

/** 托盘覆盖取景区，不移动或缩放预览。相机、裁切框、手势共享稳定坐标，提示文字保留系统字号。 */
@Composable internal fun FinderArea(
    modifier: Modifier, reserve: Dp, finder: @Composable BoxScope.() -> Unit,
    hints: @Composable BoxScope.() -> Unit, controls: @Composable () -> Unit,
    minToolSpace: Dp? = null
) {
    Layout(content = {
        Box(Modifier.fillMaxSize(),contentAlignment = Alignment.Center,content = finder)
        Box(Modifier.fillMaxSize(),contentAlignment = Alignment.Center,content = hints)
        Box(Modifier.fillMaxWidth(),contentAlignment = Alignment.Center) { controls() }
    },modifier = modifier) { children, bounds ->
        val width = bounds.maxWidth
        val height = bounds.maxHeight
        val fixed = (height-reserve.roundToPx()).coerceAtLeast(1)
        // 实测空间已扣除系统栏与快门区。给取景至少留 160 dp，超短窗口优先保证模式和滚动入口。
        val toolLimit = if (minToolSpace == null) height else {
            val minimum = if (minToolSpace > 112.dp) 96.dp else 48.dp
            val budget = maxOf(minToolSpace.roundToPx(),height - 160.dp.roundToPx())
            // 极短视口仍留出一行提示和一行取消按钮。模式列和托盘可以分别滚动。
            minOf(budget,maxOf(minimum.roundToPx(),height - 112.dp.roundToPx()),height)
        }
        val tools = children[2].measure(Constraints.fixedWidth(width).copy(maxHeight = toolLimit))
        val room = (height-tools.height).coerceAtLeast(0)
        val view = children[0].measure(Constraints.fixed(width,fixed))
        val labels = children[1].measure(Constraints.fixed(width,room))
        layout(width,height) {
            view.place(0,0)
            labels.place(0,0)
            tools.place(0,room)
        }
    }
}

@Composable internal fun CameraLayout(
    wide: Boolean,
    tools: @Composable () -> Unit, finder: @Composable BoxScope.() -> Unit,
    hints: @Composable BoxScope.() -> Unit, tray: @Composable () -> Unit,
    modes: (@Composable () -> Unit)? = null, dock: @Composable () -> Unit
) {
    val root = Modifier.fillMaxSize().background(ink).safeDrawingPadding()
    if (wide) {
        Row(root,verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.fillMaxHeight().width(61.dp).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,verticalArrangement = Arrangement.SpaceEvenly) { tools() }
            FinderArea(Modifier.weight(1f).fillMaxHeight(),54.dp,finder,hints,tray,minToolSpace = 112.dp)
            if (modes != null) Column(Modifier.width(61.dp).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally) { modes() }
            Column(Modifier.width(92.dp).fillMaxHeight().verticalScroll(rememberScrollState()),horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceEvenly) { dock() }
        }
    } else {
        Column(root,horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically) { tools() }
            val reserve = if (modes == null) 54.dp else 104.dp
            FinderArea(Modifier.fillMaxWidth().weight(1f),reserve,finder,hints,controls = {
                Column(Modifier.fillMaxWidth(),horizontalAlignment = Alignment.CenterHorizontally) {
                    // 先给底部模式/倍率控件分配空间，再约束可滚动托盘，避免展开后末排被压缩。
                    Box(Modifier.weight(1f,fill = false),contentAlignment = Alignment.Center) { tray() }
                    if (modes != null) Row(Modifier.widthIn(max = 440.dp).fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically) { modes() }
                }
            },minToolSpace = if (modes == null) 112.dp else 160.dp)
            Row(Modifier.widthIn(max = 470.dp).fillMaxWidth().height(100.dp).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.SpaceEvenly,verticalAlignment = Alignment.CenterVertically) { dock() }
        }
    }
}

@Composable internal fun ModeKey(name: String, active: Boolean, enabled: Boolean, action: () -> Unit) {
    val motion = LocalMotionEnabled.current
    val textColor by animateColorAsState(if (active) gold else if (enabled) Color.White else secondaryText.copy(.6f),
        if (motion) Motion.color else snap(),label = "mode")
    val w by animateDpAsState(if (active) 20.dp else 0.dp,if (motion) Motion.size else snap(),label = "mode bar")
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    // 模式标签没有独立底板，关掉默认方形波纹，只保留下划线与文字变色。
    Box(Modifier.sizeIn(minWidth = 50.dp,minHeight = 48.dp).namedAction(name)
        .selectable(selected = active, interactionSource = source, indication = null,
            enabled = enabled, role = Role.Tab, onClick = action),
        contentAlignment = Alignment.Center) {
        val narrow = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        Text(if (narrow && name == "参考拍摄") "参考" else name,color = textColor,fontSize = 15.sp,maxLines = 1,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
        Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp).size(w,3.dp).background(gold,CircleShape))
    }
}

@Composable internal fun DockShortcut(label: String, mark: Mark, enabled: Boolean,
                                     flip: Boolean = false, action: () -> Unit) {
    val rotation by animateFloatAsState(if (flip) 180f else 0f,
        if (LocalMotionEnabled.current) spring(.77f,340f) else snap(),label = "switch camera")
    Press(label,Modifier.size(64.dp),enabled,action = action) {
        Box(Modifier.size(50.dp).background(card,CircleShape).graphicsLayer { rotationZ = rotation },
            contentAlignment = Alignment.Center) { Glyph(mark,Color.White,26.dp) }
    }
}

@Composable internal fun ReviewButton(label: String, enabled: Boolean, action: (() -> Unit)?) {
    if (action == null) return
    val motion = LocalMotionEnabled.current
    val reveal = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(motion) {
        if (motion) reveal.animateTo(1f, tween(Motion.base)) else reveal.snapTo(1f)
    }
    Box(Modifier.graphicsLayer {
        alpha = reveal.value
        scaleX = .86f + .14f * reveal.value
        scaleY = scaleX
    }) { SymbolButton(Mark.PHOTO,label,enabled = enabled,action = action) }
}

@Composable internal fun FinderTools(
    s: Studio, live: Boolean, frame: FrameSettings, quick: Boolean,
    open: (Menu) -> Unit, ratio: () -> Unit, toggleLive: () -> Unit,
    rig: CameraRig? = null, closeCamera: (() -> Unit)? = null, review: (() -> Unit)? = null
) {
    val canTime = !s.professional && (s.mode == Mode.FRAME && !s.free && s.guide != GuideChoice.SCENERY) || (s.mode == Mode.POSE && s.referenceVisible && !s.template?.joints.isNullOrEmpty())
    SymbolButton(Mark.TIMER,"自拍",s.seconds > 0,enabled = canTime && !s.saving && !s.loading) {
        if (s.seconds > 0) s.cancel() else open(Menu.SELFIE)
    }
    Press("画幅",selected = quick,action = ratio,round = false) {
        val format = if (frame.ratio == PhotoRatio.CUSTOM) "自定" else frame.ratio.label
        Box(Modifier.border(1.5.dp,if (quick) gold else Color.White,RoundedCornerShape(6.dp))
            .padding(horizontal = 5.dp,vertical = 2.dp)) {
            Text(format,Modifier.clearAndSetSemantics { stateDescription = format },maxLines = 1,fontSize = if (format.length > 4) 11.sp else 13.sp,
                fontWeight = FontWeight.SemiBold,color = if (quick) gold else Color.White)
        }
    }
    if (rig != null && rig.limits.hasFlash) {
        SymbolButton(Mark.FLASH,"闪光灯 · ${rig.flash.label}",rig.flash != FlashChoice.OFF,enabled = !s.saving) {
            rig.chooseFlash(if (rig.flash == FlashChoice.OFF) FlashChoice.ON else FlashChoice.OFF)
        }
    }
    SymbolButton(Mark.LIVE,"实况",live,enabled = !s.saving && !s.loading,action = toggleLive)
    ReviewButton("查看刚拍的照片", !s.saving && !s.loading, review)
    if (closeCamera != null) SymbolButton(Mark.CLOSE,"收起专业相机",action = closeCamera)
    else SymbolButton(Mark.SETTINGS,"更多",active = rig?.adjusted == true) { open(Menu.TOOLS) }
}

@Composable internal fun ContextBar(s: Studio, mode: Mode, camera: String, open: (Menu) -> Unit) {
    when (mode) {
        Mode.FRAME -> Unit
        Mode.POSE -> EditBar(s,open)
        Mode.SCENE, Mode.LENS -> {
            val scene = mode == Mode.SCENE
            val text = if (scene) (if (s.locked) "解除锁定" else "锁定无人背景") else "器材与标定 · $camera"
            FilledTonalButton({ if (scene) s.lock(!s.locked) else open(Menu.GEAR) },
                enabled = !scene || (s.ready && s.error.isEmpty()),
                colors = ButtonDefaults.filledTonalButtonColors(containerColor = card,contentColor = Color.White)) {
                Glyph(if (!scene) Mark.LENS else if (s.locked) Mark.UNLOCK else Mark.LOCK,gold,18.dp)
                Spacer(Modifier.width(8.dp)); Text(text)
            }
        }
    }
}

@Composable internal fun CameraPermission(blocked: Boolean, request: () -> Unit) {
    val compact = LocalConfiguration.current.screenHeightDp < 630
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!compact) {
            Box(Modifier.size(78.dp).background(gold.copy(.11f),CircleShape),contentAlignment = Alignment.Center) {
                Glyph(Mark.CAMERA,gold,39.dp)
            }
            Text("照着拍",fontSize = 26.sp,fontWeight = FontWeight.Bold)
        }
        Text("开启取景指导，或先导入参考照",color = secondaryText,fontSize = 14.sp)
        Button(request,Modifier.heightIn(min = 48.dp)) { Text(if (blocked) "前往设置授权" else "开启相机") }
        if (!compact) Note("参考照片仅在本机分析")
    }
}

@Composable internal fun AnimatedTray(key: Tray, content: @Composable (Tray) -> Unit) {
    if (!LocalMotionEnabled.current) {
        androidx.compose.runtime.key(key) { TrayBody(key,content) }
        return
    }
    AnimatedContent(key,transitionSpec = {
        (fadeIn(tween(Motion.quick)) + slideInVertically(tween(Motion.base)) { it/8 })
            .togetherWith(fadeOut(tween(100))).using(SizeTransform(clip = true) { _,_ -> tween(Motion.base) })
    },contentAlignment = Alignment.BottomCenter,label = "camera tools") { name -> TrayBody(name,content) }
}

@Composable private fun TrayBody(name: Tray, content: @Composable (Tray) -> Unit) {
    if (name == ToolTray.COLOR || name == VideoTray.COLOR)
        Box(Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState(), reverseScrolling = true)) {
            content(name)
        }
    else if (name is Mode || name == VideoTray.NONE)
        Box(Modifier.heightIn(min = if (name == Mode.FRAME) 0.dp else 54.dp).verticalScroll(rememberScrollState()),
            contentAlignment = Alignment.Center) { content(name) }
    else Column(Modifier.widthIn(max = 560.dp).fillMaxWidth()
        .heightIn(max = if (LocalConfiguration.current.screenHeightDp < 450) 176.dp else 248.dp)
        .background(MaterialTheme.colorScheme.surface,RoundedCornerShape(20.dp))
        .verticalScroll(rememberScrollState()).padding(horizontal = 8.dp,vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally) { content(name) }
}
