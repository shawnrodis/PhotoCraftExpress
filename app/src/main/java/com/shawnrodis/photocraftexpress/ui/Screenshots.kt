package com.shawnrodis.photocraftexpress.ui

import android.app.Activity
import android.content.ContentValues
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.PixelCopy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Screenshot capture, mirroring the owner's other apps: save a picture
 * of the current screen to the Downloads folder with a stable name
 * (photocraft-home.png / photocraft-editor.png), overwritten each run.
 *
 * "Capture all sections" (About dialog / editor menu) walks [TOUR]
 * on its own: home, the editor on Looks, the editor on Adjustments,
 * then Collage — all showing the built-in [SamplePhoto] instead of
 * the real library, so the captures carry no personal data and need
 * no manual setup. Each stop waits [TourStep.settleMs] for its
 * thumbnails/preview to render, captures to Downloads, and moves on;
 * the screen the user was on comes back at the end.
 */
object Screenshots {

    /** One stop of the capture-all tour. [settleMs] covers the
     *  async thumbnail/preview renders that surface does. */
    data class TourStep(val section: String, val fileName: String, val settleMs: Long)

    val TOUR: List<TourStep> = listOf(
        TourStep("home", "photocraft-home.png", 900),
        TourStep("looks", "photocraft-editor.png", 3500),
        TourStep("adjustments", "photocraft-adjustments.png", 4000),
        TourStep("collage", "photocraft-collage.png", 2500)
    )

    /**
     * Captures the activity window after a short settle delay (so any
     * dialog/menu that triggered this has closed) and saves it as
     * [name] in Downloads. Returns true on success.
     */
    suspend fun captureScreen(
        activity: Activity,
        name: String,
        settleMs: Long = 600
    ): Boolean {
        return try {
            delay(settleMs)
            val bitmap = captureWindow(activity)
            savePng(activity, bitmap, name)
            bitmap.recycle()
            true
        } catch (e: Exception) {
            false
        }
    }

    private suspend fun captureWindow(activity: Activity): Bitmap =
        suspendCancellableCoroutine { cont ->
            val window = activity.window
            val decor = window.decorView
            val bitmap = Bitmap.createBitmap(
                decor.width.coerceAtLeast(1),
                decor.height.coerceAtLeast(1),
                Bitmap.Config.ARGB_8888
            )
            PixelCopy.request(window, bitmap, { result ->
                if (result == PixelCopy.SUCCESS) cont.resume(bitmap)
                else cont.resumeWithException(
                    IllegalStateException("screen capture failed (code $result)")
                )
            }, Handler(Looper.getMainLooper()))
        }

    private suspend fun savePng(activity: Activity, bitmap: Bitmap, name: String) {
        withContext(Dispatchers.IO) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = activity.contentResolver
                val collection =
                    MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                // Stable filename: remove our previous capture of the
                // same name first, or MediaStore renames to "(1)".
                resolver.delete(
                    collection,
                    "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND " +
                        "${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
                    arrayOf(name, Environment.DIRECTORY_DOWNLOADS + "/")
                )
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                    put(
                        MediaStore.MediaColumns.RELATIVE_PATH,
                        Environment.DIRECTORY_DOWNLOADS
                    )
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(collection, values)
                    ?: throw IllegalStateException("could not create $name in Downloads")
                resolver.openOutputStream(uri)?.use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                } ?: throw IllegalStateException("could not write $name")
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } else {
                // Android 8–9: no permission-free public Downloads;
                // use the app-specific Downloads folder instead.
                val dir = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                    ?: throw IllegalStateException("no storage available")
                FileOutputStream(File(dir, name)).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
            }
        }
    }
}
