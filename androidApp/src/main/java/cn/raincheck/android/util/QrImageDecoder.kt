package cn.raincheck.android.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Offline gallery-photo QR decoder backed by pure ZXing Core (zero GMS dependency).
 * Mirrors iOS `QrImageDecoder` behavior with safe downsampling and inverted-QR fallback.
 */
object QrImageDecoder {

    private const val MAX_INITIAL_DIMENSION = 2048
    private val FALLBACK_MAX_DIMENSIONS = intArrayOf(1600, 1024, 640)

    /**
     * Decodes the first non-empty QR payload from a content [Uri] off the main thread.
     * Returns `null` on unreadable URI, non-image data, blank image, or decode failure.
     */
    suspend fun decodeFromUri(context: Context, uri: Uri): String? =
        withContext(Dispatchers.Default) {
            val bitmap = try {
                loadBoundedSoftwareBitmap(context, uri)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            } ?: return@withContext null

            try {
                decodeBitmap(bitmap)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            } finally {
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
        }

    /**
     * Decodes a QR payload from a [Bitmap], ensuring software ARGB_8888 pixels and retrying
     * with progressive downscaled fallbacks (1600 / 1024 / 640) for high-resolution photos.
     * Never recycles the caller-owned input [bitmap].
     */
    fun decodeBitmap(bitmap: Bitmap): String? {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null

        val needsSoftwareCopy =
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && bitmap.config == Bitmap.Config.HARDWARE) ||
                bitmap.config != Bitmap.Config.ARGB_8888

        val workingBitmap = if (needsSoftwareCopy) {
            runCatching { bitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() ?: return null
        } else {
            bitmap
        }

        try {
            decodeSoftwareBitmap(workingBitmap)?.let { return it }

            val longestSide = max(workingBitmap.width, workingBitmap.height)
            for (maxDim in FALLBACK_MAX_DIMENSIONS) {
                if (longestSide <= maxDim) continue
                val scale = maxDim.toFloat() / longestSide.toFloat()
                val targetWidth = (workingBitmap.width * scale).roundToInt().coerceAtLeast(1)
                val targetHeight = (workingBitmap.height * scale).roundToInt().coerceAtLeast(1)
                val scaled = runCatching {
                    Bitmap.createScaledBitmap(workingBitmap, targetWidth, targetHeight, true)
                }.getOrNull() ?: continue

                try {
                    decodeSoftwareBitmap(scaled)?.let { return it }
                } finally {
                    if (scaled !== workingBitmap && !scaled.isRecycled) {
                        scaled.recycle()
                    }
                }
            }
            return null
        } finally {
            if (workingBitmap !== bitmap && !workingBitmap.isRecycled) {
                workingBitmap.recycle()
            }
        }
    }

    /**
     * Pure JVM-testable QR pixel decoder using ZXing Core.
     * Tries both [HybridBinarizer] and [GlobalHistogramBinarizer] on normal and inverted luminance.
     */
    fun decodePixels(pixels: IntArray, width: Int, height: Int): String? {
        if (width <= 0 || height <= 0) return null
        val requiredPixels = width.toLong() * height.toLong()
        if (requiredPixels <= 0L || pixels.size.toLong() < requiredPixels) return null

        val reader = MultiFormatReader().apply {
            setHints(
                mapOf(
                    DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                    DecodeHintType.TRY_HARDER to true,
                    DecodeHintType.ALSO_INVERTED to true,
                    DecodeHintType.CHARACTER_SET to "UTF-8",
                ),
            )
        }

        val source = RGBLuminanceSource(width, height, pixels)
        decodeLuminance(reader, source)?.let { return it }
        return decodeLuminance(reader, source.invert())
    }

    private fun decodeSoftwareBitmap(bitmap: Bitmap): String? {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return null
        val pixels = try {
            IntArray(width * height).also { buffer ->
                bitmap.getPixels(buffer, 0, width, 0, 0, width, height)
            }
        } catch (_: Throwable) {
            return null
        }
        return decodePixels(pixels, width, height)
    }

    private fun decodeLuminance(reader: MultiFormatReader, source: LuminanceSource): String? {
        tryDecode(reader, BinaryBitmap(HybridBinarizer(source)))?.let { return it }
        return tryDecode(reader, BinaryBitmap(GlobalHistogramBinarizer(source)))
    }

    private fun tryDecode(reader: MultiFormatReader, bitmap: BinaryBitmap): String? {
        return try {
            reader.decodeWithState(bitmap).text?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: Throwable) {
            null
        } finally {
            reader.reset()
        }
    }

    private fun loadBoundedSoftwareBitmap(context: Context, uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = false
                val srcWidth = info.size.width
                val srcHeight = info.size.height
                val longest = max(srcWidth, srcHeight)
                if (longest > MAX_INITIAL_DIMENSION && srcWidth > 0 && srcHeight > 0) {
                    val scale = MAX_INITIAL_DIMENSION.toFloat() / longest.toFloat()
                    val targetWidth = (srcWidth * scale).roundToInt().coerceAtLeast(1)
                    val targetHeight = (srcHeight * scale).roundToInt().coerceAtLeast(1)
                    decoder.setTargetSize(targetWidth, targetHeight)
                }
            }
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        } ?: return null

        val srcWidth = bounds.outWidth
        val srcHeight = bounds.outHeight
        if (srcWidth <= 0 || srcHeight <= 0) return null

        var sampleSize = 1
        var longest = max(srcWidth, srcHeight)
        while (longest / 2 >= MAX_INITIAL_DIMENSION) {
            sampleSize *= 2
            longest /= 2
        }

        val decodeOptions = BitmapFactory.Options().apply {
            inJustDecodeBounds = false
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOptions)
        }
    }
}
