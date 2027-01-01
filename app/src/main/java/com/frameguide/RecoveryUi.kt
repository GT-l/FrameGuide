package com.frameguide

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.*

/** No gallery writes until a recovery action is chosen. Only show the complete frame on request. */
@Composable internal fun RecoveryPanel(file: File, close: () -> Unit, message: (String) -> Unit, captures: CaptureJournal) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var error by remember { mutableStateOf("") }
    var discard by remember { mutableStateOf(false) }
    val media by produceState<Pair<Boolean,File?>>(false to null,file) {
        value = true to withContext(Dispatchers.IO) { PendingPhotos.motion(file) }
    }
    val retryable by produceState<Boolean?>(null,file) {
        value = withContext(Dispatchers.IO) { PendingPhotos.hasSettings(file) }
    }
    val motion = media.second
    fun resolve(result: String, action: (Long) -> Unit) {
        if (busy || !media.first) return
        val ticket = captures.next()
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { PendingPhotos.resolve(file) { action(ticket) } }
                message(result)
                close()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "操作失败。请检查存储空间，或查看原图后选择另存。" }
            finally { busy = false }
        }
    }
    Panel("照片未保存到相册", close, canDismiss = !busy) {
        Note("照片仅暂存在本机，24 小时后清理。可从更多 → 待恢复照片继续。")
        if (retryable == false) Note("拍摄设置未保留，请查看完整原图后决定是否保存。")
        else if (motion != null) Note("已保留实况。按设置重试会同时写入完整实况原图，单独保存静态原图会丢弃实况。")
        if (error.isNotEmpty()) PanelStatus(error, error = true)
        val image = preview
        when {
            discard -> {
                Text("永久删除这张暂存照片？")
                Button({ resolve("已丢弃暂存照片") {} }, enabled = !busy && media.first, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)) { Text("确认丢弃") }
                TextButton({ discard = false }, enabled = !busy && media.first) { Text("返回") }
            }
            image != null -> {
                Image(image.asImageBitmap(), "完整原图", Modifier.fillMaxWidth().heightIn(max = 280.dp))
                Text("原图包含取景框外的内容，未应用滤镜。确认将以上完整画面存入相册？")
                Button({ resolve("已保存完整原图") { id ->
                    publishPhoto(context.contentResolver, file, Shot(FrameGeometry(), PhotoOutput.ORIGINAL)) { uri ->
                        context.mainExecutor.execute { captures.publish(id,Recent(uri,false)) }
                    }
                } }, enabled = !busy && media.first) { Text("确认保存完整原图") }
                TextButton({ preview = null }, enabled = !busy && media.first) { Text("返回") }
            }
            else -> {
                Button({ resolve("已重试并保存") { id ->
                    val original = PendingPhotos.read(file)
                    val retry = if (motion != null && original.output == PhotoOutput.CROP)
                        original.copy(output = PhotoOutput.BOTH) else original
                    publishPhoto(context.contentResolver,file,retry,motion) { uri ->
                        context.mainExecutor.execute { captures.publish(id,Recent(uri,false)) }
                    }
                } }, enabled = !busy && media.first && retryable == true) { Text("按拍摄时的设置重试") }
                OutlinedButton({
                    busy = true
                    scope.launch {
                        try {
                            preview = withContext(Dispatchers.IO) {
                                ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                                    decoder.setTargetSampleSize((maxOf(info.size.width, info.size.height) / 640).coerceAtLeast(1))
                                }
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { error = "无法读取原图" }
                        finally { busy = false }
                    }
                }, enabled = !busy && media.first) { Text("查看完整原图") }
                TextButton({ discard = true }, enabled = !busy && media.first) { Text("丢弃照片") }
            }
        }
        if (busy) LinearProgressIndicator()
    }
}
