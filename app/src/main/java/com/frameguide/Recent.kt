package com.frameguide

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

internal data class Recent(val uri: Uri, val video: Boolean) { var timing: CaptureTiming? = null }

@Composable internal fun RecentButton(item: Recent?, enabled: Boolean, review: () -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val thumb by key(item) {
        produceState<android.graphics.Bitmap?>(null,item) {
            if (item != null) {
                if (item.timing?.profile == "burst") delay(120)
                value = withContext(Dispatchers.IO) {
                    runCatching { resolver.loadThumbnail(item.uri,android.util.Size(144,144),null) }.getOrNull()
                }
                if (value != null) item.timing?.thumbnail()
            }
        }
    }
    val label = when (item?.video) {
        true -> "查看刚录的视频"
        false -> "查看刚拍的照片"
        null -> "暂无拍摄记录"
    }
    Press(label,Modifier.size(64.dp),enabled && item != null,action = review) {
        thumb?.let {
            Image(it.asImageBitmap(),null,Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)),contentScale = ContentScale.Crop)
        } ?: Glyph(Mark.PHOTO,secondaryText,24.dp)
    }
}
