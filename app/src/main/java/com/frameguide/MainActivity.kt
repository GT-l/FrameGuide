package com.frameguide

import android.Manifest.permission.CAMERA
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.camera.view.PreviewView
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.frameguide.core.update.UpdateInstaller
import kotlinx.coroutines.*
import java.util.concurrent.Executors

private val lime=Color(0xffd7ff65)

class MainActivity: ComponentActivity() {
    private val reader by lazy { PoseReader(applicationContext) }
    private val worker=Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private fun message(s:String) = Toast.makeText(this,s,Toast.LENGTH_SHORT).show()

    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme(colorScheme=darkColorScheme(primary=lime)) { Finder() } }
    }
    override fun onDestroy() {
        super.onDestroy()
        worker.executor.execute { reader.close() }
        worker.close()
    }

    @Composable private fun Finder() {
        var allowed by remember { mutableStateOf(checkSelfPermission(CAMERA)==PackageManager.PERMISSION_GRANTED) }
        var needsSettings by rememberSaveable { mutableStateOf(false) }
        val ask = rememberLauncherForActivityResult(RequestPermission()) { granted ->
            allowed = granted
            needsSettings = !granted && !shouldShowRequestPermissionRationale(CAMERA)
        }
        var bindingKey by remember { mutableStateOf<Any?>(null) }
        var session by remember { mutableStateOf<CameraSession?>(null) }
        var ready by remember { mutableStateOf(false) }
        val view=remember { PreviewView(this).apply { implementationMode=PreviewView.ImplementationMode.COMPATIBLE } }
        val scope=rememberCoroutineScope()
        var photo by remember { mutableStateOf<Bitmap?>(null) }
        var pose by remember { mutableStateOf(emptyList<Joint>()) }
        var current by remember { mutableStateOf(emptyList<Joint>()) }
        var box by remember { mutableStateOf(IntSize.Zero) }
        var dx by remember { mutableFloatStateOf(0f) }
        var dy by remember { mutableFloatStateOf(0f) }
        var zoom by remember { mutableFloatStateOf(1f) }
        var opacity by remember { mutableFloatStateOf(.65f) }
        var mirror by remember { mutableStateOf(false) }
        var grid by remember { mutableStateOf(true) }
        var ghost by remember { mutableStateOf(true) }
        var loading by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf("") }
        var showAbout by remember { mutableStateOf(false) }
        val about = remember { UpdateState(applicationContext) }
        val pickApk = rememberLauncherForActivityResult(OpenDocument()) { uri -> if (uri != null) about.installLocalApk(uri) }
        LaunchedEffect(Unit) { UpdateInstaller.cleanupDownloadedApks(applicationContext) }
        fun reset() { dx=0f;dy=0f;zoom=1f;mirror=false }
        val pick=rememberLauncherForActivityResult(GetContent()){ uri ->
            if(uri!=null) scope.launch {
                loading=true
                try {
                    val (image,joints)=withContext(worker) {
                        val src=ImageDecoder.createSource(contentResolver,uri)
                        val bitmap=ImageDecoder.decodeBitmap(src){ d,info,_ ->
                            d.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
                            d.setTargetSampleSize((maxOf(info.size.width,info.size.height)+1279)/1280)
                        }
                        bitmap to reader.read(bitmap.copy(Bitmap.Config.ARGB_8888,false))
                    }
                    photo=image;pose=joints;reset();grid=false;ghost=true
                    if(joints.isEmpty()) message("未识别到人物，可使用透明参考图")
                } catch(e:Exception) { message("读取失败，请换一张照片重试") }
                finally { loading=false }
            }
        }
        DisposableEffect(Unit) {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> {
                        allowed = checkSelfPermission(CAMERA) == PackageManager.PERMISSION_GRANTED
                        if (allowed) needsSettings = false
                        bindingKey = Any()
                    }
                    Lifecycle.Event.ON_PAUSE -> {
                        bindingKey = null
                        session?.close()
                        ready = false
                        current = emptyList()
                    }
                    else -> Unit
                }
            }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
        DisposableEffect(allowed, bindingKey, box) {
            ready = false
            error = ""
            current = emptyList()
            val active = if (allowed && bindingKey != null && box.width > 0 && box.height > 0) CameraSession(
                this@MainActivity, view, worker.executor, reader,
                onPose = { current = it },
                onStatus = { connected, reason ->
                    ready = connected
                    error = reason
                },
                message = ::message
            ) else null
            session = active
            active?.start()
            onDispose { active?.close() }
        }
        val ratio=photo?.takeIf { box.width > 0 && box.height > 0 }?.let { it.width.toFloat()/it.height*box.height/box.width } ?: 1f
        val target=if(grid) emptyList() else pose.mapIndexed { i,_ ->
            val index=if(mirror && i in 11..32) (if(i%2==0) i-1 else i+1) else i
            project(pose[index],ratio,mirror,zoom,dx,dy)
        }
        Column(Modifier.fillMaxSize().background(Color(0xff101114)).systemBarsPadding(),horizontalAlignment=Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically) {
                Text("FrameGuide",color=lime,style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f))
                TextButton({grid=true},contentPadding=PaddingValues(horizontal=8.dp)) { Text("三分构图",color=if(grid) lime else Color.White) }
                TextButton({if(photo==null) pick.launch("image/*") else grid=false},enabled=!loading,contentPadding=PaddingValues(horizontal=8.dp)) { Text("姿势跟拍",color=if(!grid) lime else Color.White) }
                TextButton({showAbout=true},contentPadding=PaddingValues(horizontal=8.dp)) { Text("关于",color=Color.White) }
            }
            Box(Modifier.fillMaxWidth().weight(1f).clipToBounds().onSizeChanged { box=it }.pointerInput(grid){
                detectTransformGestures { _,pan,z,_ ->
                    if(!grid) {
                        dx=(dx+pan.x/size.width).coerceIn(-.6f,.6f)
                        dy=(dy+pan.y/size.height).coerceIn(-.6f,.6f)
                        zoom=(zoom*z).coerceIn(.25f,3f)
                    }
                }
            }) {
                if(allowed) AndroidView({view},Modifier.fillMaxSize())
                if(!grid && ghost) photo?.let {
                    Image(it.asImageBitmap(),null,Modifier.fillMaxSize().graphicsLayer {
                        translationX=dx*size.width;translationY=dy*size.height
                        scaleX=if(mirror) -zoom else zoom;scaleY=zoom;alpha=opacity
                    })
                }
                Canvas(Modifier.fillMaxSize()) {
                    val w=size.width
                    val h=size.height
                    fun point(p:Joint)=Offset(p.x*w,p.y*h)
                    if(grid) for(i in 1..2) {
                        drawLine(Color.White.copy(.55f),Offset(i*w/3,0f),Offset(i*w/3,h),2f)
                        drawLine(Color.White.copy(.55f),Offset(0f,i*h/3),Offset(w,i*h/3),2f)
                    }
                    if(target.isNotEmpty()) for((a,b) in links) {
                        if(minOf(target[a].confidence,target[b].confidence)<.55f) continue
                        drawLine(lime.copy(opacity),point(target[a]),point(target[b]),3.dp.toPx())
                        for(j in listOf(a,b)) drawCircle(Color.White,4.dp.toPx(),point(target[j]))
                    }
                    for(i in listOf(0,15,16,27,28)) current.getOrNull(i)?.let {
                        if(it.confidence>.6f && (!grid || i==0)) drawCircle(Color.Cyan,4.dp.toPx(),point(it))
                    }
                }
                val label=when {
                    loading -> "正在提取姿势…"
                    !allowed -> "可先导入参考照"
                    error.isNotEmpty() -> error
                    !ready -> "正在连接相机…"
                    !grid && pose.isEmpty() -> "拖动参考照 · 双指缩放"
                    else -> hint(target,current)
                }
                Text(label,Modifier.align(Alignment.TopCenter).padding(12.dp).background(Color.Black.copy(.66f),CircleShape).padding(14.dp,8.dp),color=Color.White)
                if (!allowed) {
                    Button({
                        if (needsSettings) {
                            val uri = Uri.fromParts("package", packageName, null)
                            runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)) }
                                .onFailure { message("请在系统设置中允许 FrameGuide 使用相机") }
                        } else ask.launch(CAMERA)
                    }, Modifier.align(Alignment.BottomCenter)) {
                        Text(if (needsSettings) "前往设置授权" else "开启相机")
                    }
                } else if (error.isNotEmpty()) {
                    Button({ bindingKey = Any() }, Modifier.align(Alignment.BottomCenter)) { Text("重试") }
                }
            }
            if(!grid) Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
                TextButton({ghost=!ghost}) { Text(if(ghost) "隐藏原图" else "显示原图") }
                Slider(opacity,{opacity=it},Modifier.weight(1f),valueRange=.1f..1f)
                TextButton({mirror=!mirror}) { Text("镜像") }
                TextButton({reset()}) { Text("复位") }
            }
            Row(Modifier.fillMaxWidth().padding(vertical=12.dp),horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically) {
                TextButton({pick.launch("image/*")},enabled=!loading) { Text("导入参考") }
                Button({session?.takePicture()},enabled=ready,modifier=Modifier.size(72.dp),shape=CircleShape,contentPadding=PaddingValues(0.dp)) { Text("拍照") }
                TextButton({photo=null;pose=emptyList();grid=true;reset()},enabled=photo!=null) { Text("清除模板") }
            }
        }
        if(showAbout) AboutDialog(
            state=about,
            onCheck={about.checkForUpdate(scope)},
            onBrowser={about.openInBrowser()},
            onPickLocal={pickApk.launch(arrayOf("application/vnd.android.package-archive","application/octet-stream"))},
            onDismiss={showAbout=false}
        )
    }
}
