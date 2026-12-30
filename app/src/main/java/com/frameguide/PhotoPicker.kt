package com.frameguide

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia

/** 两个图片入口共用系统照片选择器。无照片选择器的旧系统优先用图库选图。 */
internal class PhotoPicker : ActivityResultContract<Unit, Uri?>() {
    private val picker = PickVisualMedia()

    override fun createIntent(context: Context, input: Unit): Intent {
        val photo = picker.createIntent(context, PickVisualMediaRequest(PickVisualMedia.ImageOnly))
        if (photo.action != Intent.ACTION_OPEN_DOCUMENT) return photo
        val gallery = Intent(Intent.ACTION_PICK).setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,"image/*")
        return if (gallery.resolveActivity(context.packageManager) != null) gallery else photo
    }

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
        picker.parseResult(resultCode,intent)
}

/** 系统多选 Photo Picker；无 Photo Picker 时由 AndroidX 退回支持多选的 ACTION_OPEN_DOCUMENT。 */
internal const val STYLE_PHOTO_LIMIT = 12

internal class StylePhotoPicker : ActivityResultContract<Unit,List<Uri>>() {
    private val picker = androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia(STYLE_PHOTO_LIMIT)
    override fun createIntent(context: Context, input: Unit): Intent =
        picker.createIntent(context, PickVisualMediaRequest(PickVisualMedia.ImageOnly))

    override fun parseResult(resultCode: Int, intent: Intent?): List<Uri> =
        picker.parseResult(resultCode,intent).distinct()
}

/** Only grant access to the published item, never a collection or a file picker. */
internal fun reviewMediaIntent(uri: Uri, video: Boolean = false): Intent =
    Intent(Intent.ACTION_VIEW).setDataAndType(uri, if (video) "video/mp4" else "image/jpeg")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

internal fun Context.reviewMedia(uri: Uri, video: Boolean = false, unavailable: () -> Unit) {
    val error = try {
        startActivity(reviewMediaIntent(uri, video))
        return
    } catch (_: android.content.ActivityNotFoundException) {
        "没有可用的查看器，请打开系统相册"
    } catch (_: SecurityException) {
        unavailable()
        "文件已无法访问，请打开系统相册查看"
    }
    android.widget.Toast.makeText(this, error, android.widget.Toast.LENGTH_SHORT).show()
}
