package me.diamondforge.tokn.backup.qr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.camera.core.ImageProxy
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer

/**
 * QR decoder dedicated to the migration scanner. Logic mirrors the add-flow analyzer but
 * lives here so feature:backup doesn't depend on feature:add internals.
 */
internal class MigrationQrAnalyzer {
    private val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
            ),
        )
    }

    fun decode(imageProxy: ImageProxy): String? {
        val yPlane = imageProxy.planes[0]
        val yBuffer = yPlane.buffer
        val rowStride = yPlane.rowStride
        val bytes = ByteArray(yBuffer.remaining())
        yBuffer.get(bytes)
        val source = PlanarYUVLuminanceSource(
            bytes, rowStride, imageProxy.height,
            0, 0, imageProxy.width, imageProxy.height,
            false,
        )
        return decodeCameraFrame(source, useHybridBinarizer = true)
            ?: decodeCameraFrame(source, useHybridBinarizer = false)
    }

    private fun decodeCameraFrame(
        source: PlanarYUVLuminanceSource,
        useHybridBinarizer: Boolean,
    ): String? {
        val binary = BinaryBitmap(
            if (useHybridBinarizer) HybridBinarizer(source) else GlobalHistogramBinarizer(source),
        )
        return try {
            reader.decodeWithState(binary).text.takeIf(::isMigrationUri)
        } catch (_: NotFoundException) {
            null
        } catch (_: Exception) {
            null
        } finally {
            reader.reset()
        }
    }
}

private fun isMigrationUri(value: String): Boolean =
    value.startsWith("otpauth-migration://", ignoreCase = true)

internal fun decodeQrFromUri(context: Context, uri: Uri): String? {
    val bitmap = loadBitmap(context, uri) ?: return null
    return try {
        decodeQrFromBitmap(bitmap)
    } finally {
        bitmap.recycle()
    }
}

private fun loadBitmap(context: Context, uri: Uri): Bitmap? = runCatching {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val src = ImageDecoder.createSource(context.contentResolver, uri)
        ImageDecoder.decodeBitmap(src) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = false
        }
    } else {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream)
        }
    }
}.getOrNull()

private const val MAX_DECODE_DIMENSION = 2048
private const val MAX_SCALED_DIMENSION = 2560

/**
 * Robust decoding: QR codes in photos often fail a single adaptive-binarization pass
 * because they are small, blurry, or low-contrast. Try several scale × (adaptive /
 * global histogram) binarizer combinations, covering photos of screens, distant
 * shots, and low light (matching the desktop OpenCV experience that upscaling
 * before decoding helps).
 * Dense QR codes may yield a wrong (garbage) decode first, so a non-migration
 * URI does not stop the remaining attempts.
 */
internal fun decodeQrFromBitmap(bitmap: Bitmap): String? {
    val base = bitmap.downscaleToMax(MAX_DECODE_DIMENSION)
    try {
        for (scale in floatArrayOf(1f, 2f, 0.5f, 3f)) {
            val scaled = base.scaleBy(scale) ?: continue
            try {
                decodeQrOnce(scaled, useHybridBinarizer = true)
                    ?.takeIf(::isMigrationUri)?.let { return it }
                decodeQrOnce(scaled, useHybridBinarizer = false)
                    ?.takeIf(::isMigrationUri)?.let { return it }
            } finally {
                if (scaled !== base) scaled.recycle()
            }
        }
        return null
    } finally {
        if (base !== bitmap) base.recycle()
    }
}

private fun Bitmap.downscaleToMax(maxDim: Int): Bitmap {
    if (width <= maxDim && height <= maxDim) return this
    val ratio = minOf(maxDim.toFloat() / width, maxDim.toFloat() / height)
    return Bitmap.createScaledBitmap(
        this,
        (width * ratio).toInt().coerceAtLeast(1),
        (height * ratio).toInt().coerceAtLeast(1),
        true,
    )
}

private fun Bitmap.scaleBy(scale: Float): Bitmap? {
    if (scale == 1f) return this
    val scaledWidth = (width * scale).toInt().coerceAtLeast(1)
    val scaledHeight = (height * scale).toInt().coerceAtLeast(1)
    if (maxOf(scaledWidth, scaledHeight) > MAX_SCALED_DIMENSION) return null
    return Bitmap.createScaledBitmap(this, scaledWidth, scaledHeight, true)
}

private fun decodeQrOnce(bitmap: Bitmap, useHybridBinarizer: Boolean): String? {
    val workable = if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap
    else bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return null
    val width = workable.width
    val height = workable.height
    val pixels = IntArray(width * height)
    workable.getPixels(pixels, 0, width, 0, 0, width, height)
    if (workable !== bitmap) workable.recycle()
    val source = RGBLuminanceSource(width, height, pixels)
    val binary = BinaryBitmap(
        if (useHybridBinarizer) HybridBinarizer(source) else GlobalHistogramBinarizer(source),
    )
    val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
            ),
        )
    }
    return try {
        reader.decode(binary).text
    } catch (_: NotFoundException) {
        null
    } catch (_: Exception) {
        null
    }
}
