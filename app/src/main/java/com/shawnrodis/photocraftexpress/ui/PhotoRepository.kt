package com.shawnrodis.photocraftexpress.ui

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size

data class PhotoItem(val id: Long, val uri: Uri, val name: String)

/** Device photo access: MediaStore grid queries + cached thumbnails. */
object PhotoRepository {

    private const val MAX_PHOTOS = 150

    // Byte-bounded (16 MiB), not count-bounded: 80 thumbnails at
    // 360x360 ARGB was up to ~41 MB retained. Key includes the size
    // bucket so the small "jump back in" thumb and the grid thumb
    // don't evict/serve each other at the wrong resolution.
    private val thumbCache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private fun cacheKey(uri: Uri, sizePx: Int): String = "$uri@$sizePx"

    /** Synchronous cache peek so a recycled grid cell can paint its
     *  thumbnail in the first frame instead of flashing placeholder. */
    fun cachedThumbnail(uri: Uri, sizePx: Int): Bitmap? =
        thumbCache.get(cacheKey(uri, sizePx))

    fun queryPhotos(context: Context): List<PhotoItem> {
        val startedAt = System.currentTimeMillis()
        val items = mutableListOf<PhotoItem>()
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME
        )
        val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"
        try {
            val cursor = if (Build.VERSION.SDK_INT >= 30) {
                // Ask MediaStore for only the newest MAX_PHOTOS rows
                // instead of materialising the whole library cursor.
                val args = android.os.Bundle().apply {
                    putString(
                        android.content.ContentResolver.QUERY_ARG_SQL_SORT_ORDER, sortOrder
                    )
                    putInt(android.content.ContentResolver.QUERY_ARG_LIMIT, MAX_PHOTOS)
                }
                context.contentResolver.query(collection, projection, args, null)
            } else {
                context.contentResolver.query(collection, projection, null, null, sortOrder)
            }
            cursor?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                while (cursor.moveToNext() && items.size < MAX_PHOTOS) {
                    val id = cursor.getLong(idCol)
                    val uri = ContentUris.withAppendedId(collection, id)
                    items.add(PhotoItem(id, uri, cursor.getString(nameCol) ?: "Photo"))
                }
            }
        } catch (e: SecurityException) {
            Diagnostics.error(
                "photos",
                "grid query denied (media permission) after " +
                    "${System.currentTimeMillis() - startedAt}ms"
            )
            return emptyList()
        }
        Diagnostics.log(
            "photos",
            "grid query ok: ${items.size} photo(s) in " +
                "${System.currentTimeMillis() - startedAt}ms"
        )
        return items
    }

    suspend fun loadThumbnail(context: Context, uri: Uri, sizePx: Int = 360): Bitmap? {
        thumbCache.get(cacheKey(uri, sizePx))?.let { return it }
        val bmp = try {
            if (Build.VERSION.SDK_INT >= 29) {
                context.contentResolver.loadThumbnail(uri, Size(sizePx, sizePx), null)
            } else {
                BitmapBridge.loadImage(context, uri, sizePx)?.let { BitmapBridge.toBitmap(it) }
            }
        } catch (e: Exception) {
            Diagnostics.error(
                "photos",
                "thumbnail failed at ${sizePx}px: " +
                    (e.message ?: e.javaClass.simpleName)
            )
            null
        }
        if (bmp != null) thumbCache.put(cacheKey(uri, sizePx), bmp)
        return bmp
    }
}
