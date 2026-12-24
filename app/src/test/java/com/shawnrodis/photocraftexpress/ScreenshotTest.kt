package com.shawnrodis.photocraftexpress

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.shawnrodis.photocraftexpress.ui.BitmapBridge
import com.shawnrodis.photocraftexpress.ui.CollageScreen
import com.shawnrodis.photocraftexpress.ui.EditorScreen
import com.shawnrodis.photocraftexpress.ui.EditorTool
import com.shawnrodis.photocraftexpress.ui.HomeScreen
import com.shawnrodis.photocraftexpress.ui.PhotoCraftExpressTheme
import com.shawnrodis.photocraftexpress.ui.PhotoItem
import com.shawnrodis.photocraftexpress.ui.SamplePhoto
import com.shawnrodis.photocraftexpress.ui.Screenshots
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * Regenerates the README screenshots by rendering the real Compose
 * surfaces on the JVM (Robolectric native graphics) with the same
 * built-in sample photo the in-app "Capture all sections" tour
 * uses — no emulator, no phone, no personal photos. Opt-in only:
 * tools/screenshots.sh passes -PphotocraftScreenshots=true, a plain
 * unit-test run skips this class.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h892dp-xxhdpi")
class ScreenshotTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val outDir: File
        get() = File(
            System.getProperty("photocraft.screenshotDir")
                ?: "build/screenshots"
        ).apply { mkdirs() }

    private fun enabled() =
        assumeTrue(
            "screenshot generation is opt-in (tools/screenshots.sh)",
            System.getProperty("photocraft.screenshots") == "true"
        )

    /** Phone-sized surface at 2x density: 824x1784 px PNGs. */
    private fun surface(content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2f)) {
                PhotoCraftExpressTheme {
                    Box(Modifier.size(412.dp, 892.dp)) { content() }
                }
            }
        }
    }

    /**
     * The editor/collage render thumbnails and previews on
     * background dispatchers; give them real time to land, then
     * let Compose go idle before capturing.
     */
    private fun settleAndCapture(fileName: String, settleMs: Long) {
        compose.waitForIdle()
        Thread.sleep(settleMs)
        compose.waitForIdle()
        // captureToImage() waits on a draw latch that never fires
        // under Robolectric; draw the window to a canvas instead
        // (the Roborazzi approach) and crop to the surface box.
        val decor = compose.activity.window.decorView
        val full = Bitmap.createBitmap(
            decor.width.coerceAtLeast(1), decor.height.coerceAtLeast(1),
            Bitmap.Config.ARGB_8888
        )
        decor.draw(android.graphics.Canvas(full))
        val bitmap = Bitmap.createBitmap(full, 0, 0, 824, 1784)
        FileOutputStream(File(outDir, fileName)).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        println("screenshot: $fileName ${bitmap.width}x${bitmap.height}")
    }

    private fun demoPhotos(): List<PhotoItem> = (0 until 12).map { i ->
        PhotoItem(i.toLong(), Uri.parse("photocraft-sample://photo/$i"), "Sample ${i + 1}.jpg")
    }

    @Test
    fun home() {
        enabled()
        val photos = demoPhotos()
        val thumbs = photos.mapIndexed { i, item ->
            item.uri to BitmapBridge.toBitmap(SamplePhoto.paint(480, 480, variant = i))
        }.toMap()
        surface {
            HomeScreen(
                photos = photos,
                permissionGranted = true,
                lastPhotoUri = photos.first().uri,
                onRequestPermission = {},
                onPickPhoto = {},
                onPickCollage = {},
                onOpenPhoto = {},
                demoThumbnails = thumbs
            )
        }
        settleAndCapture("photocraft-home.png", 600)
    }

    private fun editor(tool: EditorTool, fileName: String, settleMs: Long) {
        enabled()
        val prepared = BitmapBridge.prepareEditorOpen(SamplePhoto.paint())
        surface {
            EditorScreen(
                prepared = prepared,
                sourceUri = Uri.parse("photocraft-sample://photo/0"),
                onBack = {},
                initialTool = tool
            )
        }
        settleAndCapture(fileName, settleMs)
    }

    @Test fun editorLooks() = editor(EditorTool.Looks, "photocraft-editor.png", 4000)
    @Test fun editorAdjustments() = editor(EditorTool.Adjustments, "photocraft-adjustments.png", 5000)
    @Test fun editorHeal() = editor(EditorTool.Heal, "photocraft-heal.png", 2000)
    @Test fun editorCrop() = editor(EditorTool.Crop, "photocraft-crop.png", 2000)
    @Test fun editorSmooth() = editor(EditorTool.Smooth, "photocraft-smooth.png", 3000)
    @Test fun editorFace() = editor(EditorTool.Face, "photocraft-face.png", 3000)
    @Test fun editorReshape() = editor(EditorTool.Reshape, "photocraft-reshape.png", 3000)
    @Test fun editorMakeup() = editor(EditorTool.Makeup, "photocraft-makeup.png", 3000)
    @Test fun editorDraw() = editor(EditorTool.Draw, "photocraft-draw.png", 2000)
    @Test fun editorBackground() = editor(EditorTool.Background, "photocraft-background.png", 3000)
    @Test fun editorInsertObjects() = editor(EditorTool.InsertObjects, "photocraft-insert-objects.png", 2000)
    @Test fun editorOverlays() = editor(EditorTool.Overlays, "photocraft-overlays.png", 2000)
    @Test fun editorText() = editor(EditorTool.Text, "photocraft-text.png", 2000)
    @Test fun editorStickers() = editor(EditorTool.Stickers, "photocraft-stickers.png", 2000)
    @Test fun editorBorders() = editor(EditorTool.Borders, "photocraft-borders.png", 2000)
    @Test fun editorEyes() = editor(EditorTool.Eyes, "photocraft-eyes.png", 3000)

    @Test
    fun collage() {
        enabled()
        val bitmaps = (0 until 4).map { i ->
            BitmapBridge.toBitmap(SamplePhoto.paint(720, 540, variant = i + 1))
        }
        surface {
            CollageScreen(
                uris = emptyList(),
                onBack = {},
                demoBitmaps = bitmaps
            )
        }
        settleAndCapture("photocraft-collage.png", 2500)
    }
}

/** The tour plan is the contract both capture paths share. */
class ScreenshotTourTest {

    @Test
    fun tourCoversEverySectionOnceWithStableNames() {
        val tour = Screenshots.TOUR
        // Home, every editor tab exactly once, then collage.
        assert(tour.first().section == "home" && tour.first().tool == null)
        assert(tour.last().section == "collage" && tour.last().tool == null)
        assert(tour.mapNotNull { it.tool } == EditorTool.values().toList())
        assert(tour.map { it.section }.distinct().size == tour.size)
        assert(tour.map { it.fileName }.distinct().size == tour.size)
        assert(tour.all { it.fileName.startsWith("photocraft-") && it.fileName.endsWith(".png") })
        assert(tour.all { it.settleMs > 0 })
        // Long-standing README names stay put.
        assert(tour.single { it.tool == EditorTool.Looks }.fileName ==
            "photocraft-editor.png")
        assert(tour.single { it.tool == EditorTool.Adjustments }.fileName ==
            "photocraft-adjustments.png")
    }

    @Test
    fun samplePhotoIsDeterministicAndOpaque() {
        val a = SamplePhoto.paint(64, 48, variant = 2)
        val b = SamplePhoto.paint(64, 48, variant = 2)
        assert(a.pixels.contentEquals(b.pixels))
        assert(a.pixels.all { (it ushr 24) == 0xFF })
        // Not a flat fill: the scene has real variation.
        assert(a.pixels.distinct().size > 100)
    }
}
