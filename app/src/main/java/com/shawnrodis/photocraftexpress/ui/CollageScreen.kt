package com.shawnrodis.photocraftexpress.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shawnrodis.photocraftexpress.engine.CollageMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max

/**
 * Collage (v0.2.10): home > Collage, pick up to nine photos, choose a
 * layout (Grid/Rows/Columns), canvas aspect, spacing and background,
 * then Save or Share. Rendering is on-device; each photo is centre-
 * cropped into its cell.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollageScreen(
    uris: List<Uri>,
    onBack: () -> Unit,
    // Screenshot tour only: bitmaps supplied directly, nothing is
    // loaded from (or saved back to) the library.
    demoBitmaps: List<Bitmap>? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var bitmaps by remember { mutableStateOf(demoBitmaps ?: emptyList()) }
    var layout by remember { mutableStateOf(CollageMath.Layout.GRID) }
    var aspect by remember { mutableStateOf(1f) }
    var spacing by remember { mutableStateOf(0.015f) }
    var background by remember { mutableStateOf(-0x1000000) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(uris, demoBitmaps) {
        if (demoBitmaps != null) {
            bitmaps = demoBitmaps
            return@LaunchedEffect
        }
        val wanted = uris.take(CollageMath.MAX_PHOTOS)
        bitmaps = withContext(Dispatchers.IO) {
            wanted.mapNotNull { uri ->
                BitmapBridge.loadImage(context, uri, maxLongEdge = 1600, logLabel = "collage open")
                    ?.let { BitmapBridge.toBitmap(it) }
            }
        }
        // Per-photo failures log in loadImage; this ties the count
        // to the collage the user actually sees.
        if (bitmaps.size < wanted.size) {
            Diagnostics.error(
                "image",
                "collage open: ${bitmaps.size} of ${wanted.size} photo(s) " +
                    "loaded, ${wanted.size - bitmaps.size} dropped"
            )
        }
    }

    // Preview renders off the main thread (it used to render a
    // 1080px collage inside composition, so every spacing-slider
    // tick blocked a frame). The short delay lets rapid ticks
    // cancel before a render starts; the previous preview stays
    // on screen meanwhile.
    // Demo bitmaps are already in hand, so their preview renders
    // up front instead of after the loading effect — the
    // screenshot tour's collage stop is never a loading screen.
    var preview by remember {
        mutableStateOf(
            demoBitmaps?.takeIf { it.isNotEmpty() }?.let {
                renderCollage(it, layout, aspect, spacing, background, longEdge = 1080)
            }
        )
    }
    LaunchedEffect(bitmaps, layout, aspect, spacing, background) {
        if (bitmaps.isEmpty()) {
            preview = null
        } else {
            kotlinx.coroutines.delay(16)
            preview = withContext(Dispatchers.Default) {
                renderCollage(bitmaps, layout, aspect, spacing, background, longEdge = 1080)
            }
        }
    }

    Column(modifier = modifier.fillMaxSize().background(AppBg)) {
        TopAppBar(
            title = { Text("Collage", fontWeight = FontWeight.Bold) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = AppBg,
                titleContentColor = Color.White,
                navigationIconContentColor = Color.White
            )
        )
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp)
        ) {
            if (preview != null) {
                Image(
                    bitmap = remember(preview) { preview!!.asImageBitmap() },
                    contentDescription = "Collage preview",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(aspect)
                        .padding(16.dp)
                )
            } else {
                Text(
                    "Loading photos…",
                    color = Color(0xFFBDBDBD),
                    modifier = Modifier.padding(16.dp)
                )
            }
            Text(
                "${bitmaps.size} photo${if (bitmaps.size == 1) "" else "s"}",
                fontSize = 13.sp, color = Color(0xFFBDBDBD),
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            ModeChips(
                options = listOf("Grid", "Rows", "Columns"),
                selected = when (layout) {
                    CollageMath.Layout.GRID -> "Grid"
                    CollageMath.Layout.ROWS -> "Rows"
                    CollageMath.Layout.COLUMNS -> "Columns"
                },
                onSelect = {
                    layout = when (it) {
                        "Rows" -> CollageMath.Layout.ROWS
                        "Columns" -> CollageMath.Layout.COLUMNS
                        else -> CollageMath.Layout.GRID
                    }
                }
            )
            ModeChips(
                options = listOf("1:1", "4:5", "16:9", "9:16"),
                selected = when (aspect) {
                    4f / 5f -> "4:5"
                    16f / 9f -> "16:9"
                    9f / 16f -> "9:16"
                    else -> "1:1"
                },
                onSelect = {
                    aspect = when (it) {
                        "4:5" -> 4f / 5f
                        "16:9" -> 16f / 9f
                        "9:16" -> 9f / 16f
                        else -> 1f
                    }
                }
            )
            Column(Modifier.padding(horizontal = 16.dp)) {
                ToolSlider(
                    "Spacing", spacing, 0f..0.06f,
                    { spacing = it }, {}, format = { "${(it * 100).toInt()}%" }
                )
            }
            Text(
                "Background", fontSize = 13.sp, color = Color(0xFFE0E0E0),
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            ColorChips(selected = background, onSelect = { background = it })
            Spacer(Modifier.height(8.dp))
            Row(Modifier.padding(horizontal = 16.dp)) {
                Button(
                    enabled = !busy && bitmaps.isNotEmpty(),
                    onClick = {
                        if (uris.isEmpty()) return@Button
                        busy = true
                        scope.launch {
                            val bmp = withContext(Dispatchers.IO) {
                                renderCollage(bitmaps, layout, aspect, spacing, background, longEdge = 2048)
                            }
                            val msg = withContext(Dispatchers.IO) {
                                Exporter.saveToGallery(
                                    context, bmp, ExportFormat.JPEG, 90,
                                    "PhotoCraftCollage_${System.currentTimeMillis()}.jpg",
                                    uris.first()
                                )
                            }
                            busy = false
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Accent),
                    modifier = Modifier.weight(1f)
                ) { Text("Save") }
                Spacer(Modifier.padding(horizontal = 6.dp))
                Button(
                    enabled = !busy && bitmaps.isNotEmpty(),
                    onClick = {
                        if (uris.isEmpty()) return@Button
                        busy = true
                        scope.launch {
                            val bmp = withContext(Dispatchers.IO) {
                                renderCollage(bitmaps, layout, aspect, spacing, background, longEdge = 2048)
                            }
                            val msg = Exporter.shareImage(
                                context, bmp, ExportFormat.JPEG, 90,
                                "PhotoCraftCollage_${System.currentTimeMillis()}.jpg",
                                uris.first()
                            )
                            busy = false
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Accent),
                    modifier = Modifier.weight(1f)
                ) { Text("Share") }
            }
            HintText("Pick up to nine photos. Each photo is centre-cropped into its cell.")
        }
    }
}

/** Renders the collage at the given long edge. */
fun renderCollage(
    bitmaps: List<Bitmap>,
    layout: CollageMath.Layout,
    aspect: Float,
    spacing: Float,
    background: Int,
    longEdge: Int
): Bitmap {
    val (fullW, fullH) = CollageMath.canvasSize(aspect)
    val scale = longEdge.toFloat() / max(fullW, fullH)
    val w = (fullW * scale).toInt().coerceAtLeast(1)
    val h = (fullH * scale).toInt().coerceAtLeast(1)
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawColor(background)
    val cells = CollageMath.cells(bitmaps.size, layout, spacing)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    bitmaps.zip(cells).forEach { (bmp, cell) ->
        val dst = RectF(
            cell.left * w, cell.top * h,
            (cell.left + cell.width) * w, (cell.top + cell.height) * h
        )
        // Centre-crop source to the cell aspect.
        val cellAspect = dst.width() / dst.height()
        val srcAspect = bmp.width.toFloat() / bmp.height
        val src = if (srcAspect > cellAspect) {
            val cropW = (bmp.height * cellAspect).toInt()
            val x0 = (bmp.width - cropW) / 2
            Rect(x0, 0, x0 + cropW, bmp.height)
        } else {
            val cropH = (bmp.width / cellAspect).toInt()
            val y0 = (bmp.height - cropH) / 2
            Rect(0, y0, bmp.width, y0 + cropH)
        }
        canvas.drawBitmap(bmp, src, dst, paint)
    }
    return out
}
