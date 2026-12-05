package app.tapwell

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * QR tags carry the same `tapwell-tag:` identity as Tapwell code tags, so pairing, matching and removal use the
 * existing tag rules. Like any tag, a QR code is convenience enforcement: a photo or copy of it works too.
 */
internal fun newQrTagCode(): String = TAGFOLD_PREFIX + java.util.UUID.randomUUID().toString()

internal sealed interface QrScanResult {
    data class Tag(val tag: ScannedTag) : QrScanResult
    data object NotTapwell : QrScanResult
    data object Cancelled : QrScanResult
    data class Failed(val message: String) : QrScanResult
}

/** Google's code scanner shows its own camera screen inside Play services; Tapwell never gets camera access. */
internal fun scanQrTag(activity: Activity, done: (QrScanResult) -> Unit) {
    val options = GmsBarcodeScannerOptions.Builder()
        .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
        .enableAutoZoom()
        .build()
    GmsBarcodeScanning.getClient(activity, options).startScan()
        .addOnSuccessListener { barcode ->
            val code = barcode.rawValue?.trim()?.let(::tagfoldIdentity)
            done(if (code == null) QrScanResult.NotTapwell else QrScanResult.Tag(ScannedTag(null, code)))
        }
        .addOnCanceledListener { done(QrScanResult.Cancelled) }
        .addOnFailureListener { error ->
            done(QrScanResult.Failed(
                if (error is MlKitException && error.errorCode == MlKitException.UNAVAILABLE)
                    "Google’s QR scanner is still downloading. Check your connection and try again in a minute."
                else "The QR scanner couldn’t start. Update Google Play services and try again."
            ))
        }
}

/** A printable card: the code with a quiet zone, the tag's name and the task it belongs to. */
internal fun qrTagImage(code: String, name: String, task: String, size: Int = 1080): Bitmap {
    val matrix = QRCodeWriter().encode(code, BarcodeFormat.QR_CODE, size, size,
        mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 4))
    val textHeight = size / 4
    val bitmap = Bitmap.createBitmap(size, size + textHeight, Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(Color.WHITE)
    val pixels = IntArray(size * size) { index -> if (matrix.get(index % size, index / size)) Color.BLACK else Color.WHITE }
    bitmap.setPixels(pixels, 0, size, 0, 0, size, size)
    val canvas = Canvas(bitmap)
    val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK; textAlign = Paint.Align.CENTER; textSize = size / 14f; typeface = Typeface.DEFAULT_BOLD
    }
    val caption = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.DKGRAY; textAlign = Paint.Align.CENTER; textSize = size / 22f
    }
    canvas.drawText(name.take(32), size / 2f, size + textHeight * 0.38f, title)
    canvas.drawText("Tapwell · $task", size / 2f, size + textHeight * 0.72f, caption)
    return bitmap
}

/** Saves to Pictures/Tapwell; no storage permission is needed on Android 10 and later. */
internal fun saveQrTagImage(context: Context, bitmap: Bitmap, name: String): Uri? {
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "Tapwell-${name.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifEmpty { "tag" }}.png")
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Tapwell")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
    return try {
        resolver.openOutputStream(uri)!!.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        uri
    } catch (error: Exception) {
        resolver.delete(uri, null, null)
        null
    }
}

internal fun shareQrTagImage(activity: Activity, uri: Uri) {
    val send = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    activity.startActivity(Intent.createChooser(send, "Print or share QR tag"))
}
