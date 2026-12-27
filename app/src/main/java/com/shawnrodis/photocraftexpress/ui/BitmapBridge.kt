package com.shawnrodis.photocraftexpress.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.shawnrodis.photocraftexpress.engine.PixelImage
import kotlin.math.max

/** Conversions between Android Bitmaps and the engine's [PixelImage]. */
object BitmapBridge {

    fun toPixelImage(bitmap: Bitmap): PixelImage {
        val w = bitmap.width
        val h = bitmap.height
        val px = IntArray(w * h)
        bitmap.getPixels(px, 0, w, 0, 0, w, h)
        return PixelImage(px, w, h)
    }

    fun toBitmap(img: PixelImage): Bitmap {
        val bmp = Bitmap.createBitmap(img.width, img.height, Bitmap.Config.ARGB_8888)
        bmp.setPixels(img.pixels, 0, img.width, 0, 0, img.width, img.height)
        return bmp
    }

    /** Target size for a downscale to at most [maxLongEdge] on the
     *  long edge (unchanged when already smaller). Pure. */
    fun downscaleDims(width: Int, height: Int, maxLongEdge: Int): Pair<Int, Int> {
        val longEdge = max(width, height)
        if (longEdge <= maxLongEdge) return width to height
        val scale = maxLongEdge.toFloat() / longEdge
        return max(1, (width * scale).toInt()) to max(1, (height * scale).toInt())
    }

    /** Downscales so the long edge is at most [maxLongEdge] (no-op if smaller). */
    fun downscale(img: PixelImage, maxLongEdge: Int): PixelImage {
        val (nw, nh) = downscaleDims(img.width, img.height, maxLongEdge)
        if (nw == img.width && nh == img.height) return img
        val full = toBitmap(img)
        val scaled = Bitmap.createScaledBitmap(full, nw, nh, true)
        if (scaled !== full) full.recycle()
        val out = toPixelImage(scaled)
        scaled.recycle()
        return out
    }

    /** Downscales an existing bitmap to a [PixelImage] without
     *  re-materializing the source — the caller keeps ownership of
     *  [bitmap] (it is not recycled). */
    fun downscaleBitmap(bitmap: Bitmap, maxLongEdge: Int): PixelImage {
        val (nw, nh) = downscaleDims(bitmap.width, bitmap.height, maxLongEdge)
        if (nw == bitmap.width && nh == bitmap.height) return toPixelImage(bitmap)
        val scaled = Bitmap.createScaledBitmap(bitmap, nw, nh, true)
        val out = toPixelImage(scaled)
        if (scaled !== bitmap) scaled.recycle()
        return out
    }

    /**
     * Everything the editor needs at open, prepared in one pass:
     * the source bitmap plus the 1024px preview base, its 512px
     * drag-time base, and the 240px Looks-thumbnail base. All
     * three downscales derive from the one source bitmap instead
     * of each re-materializing the full-size photo (the old
     * remember{} blocks did three full-size bitmap conversions on
     * the main thread during first composition). Call off the
     * main thread.
     */
    class PreparedEditor(
        val source: PixelImage,
        val sourceBitmap: Bitmap,
        val previewBase: PixelImage,
        val previewBaseDrag: PixelImage,
        val lookThumbBase: PixelImage
    )

    fun prepareEditorOpen(source: PixelImage): PreparedEditor {
        val sourceBitmap = toBitmap(source)
        // 1024px preview base, kept as a bitmap long enough to
        // derive the 512px drag base from it (not from the source).
        val (pw, ph) = downscaleDims(source.width, source.height, 1024)
        val previewBitmap = if (pw == source.width && ph == source.height) {
            sourceBitmap
        } else {
            Bitmap.createScaledBitmap(sourceBitmap, pw, ph, true)
        }
        val previewBase = toPixelImage(previewBitmap)
        val previewBaseDrag = downscaleBitmap(previewBitmap, 512)
        if (previewBitmap !== sourceBitmap) previewBitmap.recycle()
        val lookThumbBase = downscaleBitmap(sourceBitmap, 240)
        return PreparedEditor(
            source, sourceBitmap, previewBase, previewBaseDrag, lookThumbBase
        )
    }

    /**
     * Loads a photo from [uri], EXIF-corrected, sampled so its long edge is
     * at most [maxLongEdge] and its pixel count stays under [maxPixels].
     * Returns null if the image cannot be decoded.
     */
    fun loadImage(
        context: Context, uri: Uri, maxLongEdge: Int, maxPixels: Long = Long.MAX_VALUE,
        logLabel: String? = null
    ): PixelImage? {
        // Diagnostics: labelled loads (open, export source, collage,
        // inserted photo) log success/failure with dimensions and
        // timing only — never the file name. Unlabelled loads
        // (thumbnails) stay quiet.
        val startedAt = System.currentTimeMillis()
        val result = try {
            loadImageInner(context, uri, maxLongEdge, maxPixels)
        } catch (e: Exception) {
            if (logLabel != null) {
                Diagnostics.error(
                    "image",
                    "$logLabel failed after ${System.currentTimeMillis() - startedAt}ms",
                    e
                )
            }
            throw e
        }
        if (logLabel != null) {
            if (result == null) {
                Diagnostics.error(
                    "image",
                    "$logLabel failed (undecodable) after " +
                        "${System.currentTimeMillis() - startedAt}ms"
                )
            } else {
                Diagnostics.log(
                    "image",
                    "$logLabel ok: ${result.width}x${result.height} " +
                        "(cap ${maxLongEdge}px) in " +
                        "${System.currentTimeMillis() - startedAt}ms"
                )
            }
        }
        return result
    }

    private fun loadImageInner(context: Context, uri: Uri, maxLongEdge: Int, maxPixels: Long): PixelImage? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (true) {
            val w = bounds.outWidth / sample
            val h = bounds.outHeight / sample
            val longEdge = max(w, h)
            val pixels = w.toLong() * h.toLong()
            if ((longEdge <= maxLongEdge || sample >= 32) && pixels <= maxPixels) break
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        var bmp = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        bmp = applyExifOrientation(context, uri, bmp)
        // The power-of-two sampler can leave us slightly over the caps for
        // extreme aspect ratios; finish with an exact scale if needed.
        val img = toPixelImage(bmp)
        bmp.recycle()
        val overEdge = max(img.width, img.height) > maxLongEdge
        val overPixels = img.width.toLong() * img.height.toLong() > maxPixels
        return if (overEdge || overPixels) {
            val edgeScale = if (overEdge) maxLongEdge.toFloat() / max(img.width, img.height) else 1f
            val pixScale = if (overPixels) kotlin.math.sqrt(maxPixels.toDouble() / (img.width.toDouble() * img.height)).toFloat() else 1f
            val target = max(1, (max(img.width, img.height) * minOf(edgeScale, pixScale)).toInt())
            downscale(img, target)
        } else {
            img
        }
    }

    private fun applyExifOrientation(context: Context, uri: Uri, bmp: Bitmap): Bitmap {
        val orientation = try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (e: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f); matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f); matrix.postScale(-1f, 1f)
            }
            else -> return bmp
        }
        return try {
            val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
            if (rotated !== bmp) bmp.recycle()
            rotated
        } catch (e: Exception) {
            bmp
        }
    }
}
