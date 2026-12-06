package com.sudhanshu.gallery

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorMatrixColorFilter
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt
import android.graphics.Canvas as ACanvas
import android.graphics.ColorMatrix as AColorMatrix
import android.graphics.Matrix as AMatrix
import android.graphics.Paint as APaint
import android.graphics.Path as APath
import androidx.compose.ui.graphics.ColorMatrix as CColorMatrix

/* ================================================================== */
/* Model                                                               */
/* ================================================================== */

enum class Tool(val label: String) {
    Crop("Crop"), Rotate("Rotate"), Adjust("Adjust"), Filters("Filters"), Draw("Draw"), Text("Text")
}

/** Points and width are stored as fractions of the image so they survive resizing. */
class InkStroke(val color: Color, val width: Float) {
    val pts = mutableStateListOf<Offset>()
}

class TextItem(text: String, x: Float, y: Float, color: Color, size: Float) {
    var text by mutableStateOf(text)
    var x by mutableFloatStateOf(x)
    var y by mutableFloatStateOf(y)
    var color by mutableStateOf(color)
    var size by mutableFloatStateOf(size)
}

private class FilterDef(val name: String, val m: FloatArray?)

private fun contrastBrightM(c: Float, b: Float): AColorMatrix {
    val t = (-0.5f * c + 0.5f) * 255f + b
    return AColorMatrix(
        floatArrayOf(
            c, 0f, 0f, 0f, t,
            0f, c, 0f, 0f, t,
            0f, 0f, c, 0f, t,
            0f, 0f, 0f, 1f, 0f
        )
    )
}

private val FILTERS = listOf(
    FilterDef("Original", null),
    FilterDef("B&W", AColorMatrix().apply { setSaturation(0f) }.array),
    FilterDef(
        "Sepia", floatArrayOf(
            0.393f, 0.769f, 0.189f, 0f, 0f,
            0.349f, 0.686f, 0.168f, 0f, 0f,
            0.272f, 0.534f, 0.131f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f
        )
    ),
    FilterDef("Vivid", AColorMatrix().apply { setSaturation(1.6f); postConcat(contrastBrightM(1.1f, 0f)) }.array),
    FilterDef("Cool", AColorMatrix().apply { setScale(0.9f, 1f, 1.15f, 1f) }.array),
    FilterDef("Warm", AColorMatrix().apply { setScale(1.15f, 1.02f, 0.88f, 1f) }.array),
    FilterDef("Fade", AColorMatrix().apply { setSaturation(0.7f); postConcat(contrastBrightM(0.85f, 25f)) }.array),
    FilterDef("Noir", AColorMatrix().apply { setSaturation(0f); postConcat(contrastBrightM(1.5f, -20f)) }.array),
    FilterDef(
        "Invert", floatArrayOf(
            -1f, 0f, 0f, 0f, 255f,
            0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f
        )
    )
)

private val PALETTE = listOf(
    Color.White, Color.Black, Color.Red, Color(0xFFFF9800), Color.Yellow,
    Color.Green, Color.Cyan, Color.Blue, Color.Magenta
)

class EditState(initial: Bitmap) {
    var bmp by mutableStateOf(initial)
    private val history = ArrayDeque<Bitmap>()
    private var historySize by mutableIntStateOf(0)

    var brightness by mutableFloatStateOf(0f)     // -1..1
    var contrast by mutableFloatStateOf(1f)       // 0.5..1.5
    var saturation by mutableFloatStateOf(1f)     // 0..2
    var warmth by mutableFloatStateOf(0f)         // -1..1
    var filter by mutableIntStateOf(0)

    val strokes = mutableStateListOf<InkStroke>()
    val texts = mutableStateListOf<TextItem>()

    fun colorIsIdentity() =
        filter == 0 && brightness == 0f && contrast == 1f && saturation == 1f && warmth == 0f

    fun colorMatrix(): AColorMatrix {
        val m = AColorMatrix()
        FILTERS[filter].m?.let { m.postConcat(AColorMatrix(it)) }
        m.postConcat(AColorMatrix().apply { setSaturation(saturation) })
        m.postConcat(AColorMatrix().apply { setScale(1f + warmth * 0.15f, 1f, 1f - warmth * 0.15f, 1f) })
        m.postConcat(contrastBrightM(contrast, brightness * 80f))
        return m
    }

    fun resetColor() { brightness = 0f; contrast = 1f; saturation = 1f; warmth = 0f; filter = 0 }

    val undoable get() = strokes.isNotEmpty() || texts.isNotEmpty() || historySize > 0
    val modified get() = undoable || !colorIsIdentity()

    fun push(b: Bitmap) {
        history.addLast(bmp)
        while (history.size > 5) history.removeFirst()
        historySize = history.size
        bmp = b
    }

    /** Bakes pending strokes/text into the bitmap (needed before any geometry change). */
    fun commit() {
        if (strokes.isEmpty() && texts.isEmpty()) return
        push(bakeOverlays(bmp, strokes.toList(), texts.toList()))
        strokes.clear(); texts.clear()
    }

    fun undo() {
        when {
            strokes.isNotEmpty() -> strokes.removeAt(strokes.lastIndex)
            texts.isNotEmpty() -> texts.removeAt(texts.lastIndex)
            history.isNotEmpty() -> { bmp = history.removeLast(); historySize = history.size }
        }
    }
}

/* ================================================================== */
/* Bitmap helpers                                                      */
/* ================================================================== */

private fun loadEditable(ctx: Context, uri: Uri, maxEdge: Int = 3000): Bitmap {
    val src = ImageDecoder.createSource(ctx.contentResolver, uri)
    return ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val w = info.size.width
        val h = info.size.height
        val s = maxOf(w, h) / maxEdge.toFloat()
        if (s > 1f) decoder.setTargetSize((w / s).roundToInt(), (h / s).roundToInt())
    }
}

private fun applyColor(src: Bitmap, m: AColorMatrix): Bitmap {
    val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
    val p = APaint(APaint.FILTER_BITMAP_FLAG)
    p.colorFilter = ColorMatrixColorFilter(m)
    ACanvas(out).drawBitmap(src, 0f, 0f, p)
    return out
}

private fun transform(src: Bitmap, m: AMatrix): Bitmap =
    Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)

private fun bakeOverlays(src: Bitmap, strokes: List<InkStroke>, texts: List<TextItem>): Bitmap {
    val out = src.copy(Bitmap.Config.ARGB_8888, true)
    val c = ACanvas(out)
    val w = out.width.toFloat()
    val h = out.height.toFloat()
    for (s in strokes) {
        val pts = s.pts.toList()
        if (pts.isEmpty()) continue
        val p = APaint(APaint.ANTI_ALIAS_FLAG).apply {
            color = s.color.toArgb()
            style = APaint.Style.STROKE
            strokeWidth = s.width * w
            strokeCap = APaint.Cap.ROUND
            strokeJoin = APaint.Join.ROUND
        }
        if (pts.size == 1) {
            c.drawPoint(pts[0].x * w, pts[0].y * h, p)
        } else {
            val path = APath()
            pts.forEachIndexed { i, o ->
                if (i == 0) path.moveTo(o.x * w, o.y * h) else path.lineTo(o.x * w, o.y * h)
            }
            c.drawPath(path, p)
        }
    }
    for (t in texts) {
        if (t.text.isBlank()) continue
        val p = APaint(APaint.ANTI_ALIAS_FLAG).apply {
            color = t.color.toArgb()
            textSize = t.size * w
            typeface = Typeface.DEFAULT_BOLD
        }
        c.drawText(t.text, t.x * w, t.y * h - p.fontMetrics.ascent, p)
    }
    return out
}

private fun encode(b: Bitmap, name: String): ByteArray {
    val lower = name.lowercase()
    val (fmt, q) = when {
        lower.endsWith(".png") -> Bitmap.CompressFormat.PNG to 100
        lower.endsWith(".webp") -> Bitmap.CompressFormat.WEBP_LOSSY to 95
        else -> Bitmap.CompressFormat.JPEG to 95
    }
    val bos = ByteArrayOutputStream()
    b.compress(fmt, q, bos)
    return bos.toByteArray()
}

private fun saveCopy(ctx: Context, bmp: Bitmap, originalName: String): Uri? {
    val lower = originalName.lowercase()
    val ext = when { lower.endsWith(".png") -> "png"; lower.endsWith(".webp") -> "webp"; else -> "jpg" }
    val mime = when (ext) { "png" -> "image/png"; "webp" -> "image/webp"; else -> "image/jpeg" }
    val base = originalName.substringBeforeLast('.')
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "${base}_edited_${System.currentTimeMillis()}.$ext")
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Edited")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = ctx.contentResolver.insert(
        MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values
    ) ?: return null
    ctx.contentResolver.openOutputStream(uri)?.use { it.write(encode(bmp, originalName)) }
    values.clear()
    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
    ctx.contentResolver.update(uri, values, null, null)
    return uri
}

private fun fitRect(cw: Float, ch: Float, iw: Int, ih: Int): Rect {
    val s = minOf(cw / iw, ch / ih)
    val w = iw * s
    val h = ih * s
    return Rect((cw - w) / 2f, (ch - h) / 2f, (cw + w) / 2f, (ch + h) / 2f)
}

private fun rectForAspect(b: Rect, a: Float?): Rect {
    if (a == null) return b
    var w = b.width
    var h = w / a
    if (h > b.height) { h = b.height; w = h * a }
    return Rect(b.center.x - w / 2, b.center.y - h / 2, b.center.x + w / 2, b.center.y + h / 2)
}

private fun moveRect(r: Rect, d: Offset, b: Rect): Rect {
    val dx = d.x.coerceIn(b.left - r.left, b.right - r.right)
    val dy = d.y.coerceIn(b.top - r.top, b.bottom - r.bottom)
    return r.translate(dx, dy)
}

private fun resizeRect(corner: Int, p: Offset, r: Rect, b: Rect, aspect: Float?, minPx: Float): Rect {
    val left = corner == 0 || corner == 2
    val top = corner == 0 || corner == 1
    val ox = if (left) r.right else r.left
    val oy = if (top) r.bottom else r.top
    val sx = if (left) -1f else 1f
    val sy = if (top) -1f else 1f
    val maxW = if (left) ox - b.left else b.right - ox
    val maxH = if (top) oy - b.top else b.bottom - oy
    var w = ((p.x - ox) * sx).coerceIn(minPx, maxW.coerceAtLeast(minPx))
    var h = ((p.y - oy) * sy).coerceIn(minPx, maxH.coerceAtLeast(minPx))
    if (aspect != null) {
        if (w / h > aspect) w = h * aspect else h = w / aspect
        if (w > maxW) { w = maxW; h = w / aspect }
        if (h > maxH) { h = maxH; w = h * aspect }
    }
    val nx = ox + sx * w
    val ny = oy + sy * h
    return Rect(minOf(ox, nx), minOf(oy, ny), maxOf(ox, nx), maxOf(oy, ny))
}

/* ================================================================== */
/* Screen                                                              */
/* ================================================================== */

@Composable
fun EditorScreen(item: Img, onClose: () -> Unit, onSaved: () -> Unit) {
    val ctx = LocalContext.current
    var st by remember { mutableStateOf<EditState?>(null) }
    var failed by remember { mutableStateOf(false) }
    var confirmExit by remember { mutableStateOf(false) }

    LaunchedEffect(item.uri) {
        val b = withContext(Dispatchers.IO) { runCatching { loadEditable(ctx, item.uri) }.getOrNull() }
        if (b == null) failed = true else st = EditState(b)
    }
    BackHandler { if (st?.modified == true) confirmExit = true else onClose() }

    MaterialTheme(colorScheme = darkColorScheme()) {
        Surface(Modifier.fillMaxSize(), color = Color(0xFF121212)) {
            val s = st
            if (s == null) {
                Box(Modifier.fillMaxSize(), Alignment.Center) {
                    if (failed) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Can't open this image for editing")
                            Spacer(Modifier.height(12.dp))
                            Button(onClose) { Text("Close") }
                        }
                    } else CircularProgressIndicator()
                }
            } else {
                EditorBody(item, s, onClose = {
                    if (s.modified) confirmExit = true else onClose()
                }, onSaved = onSaved)
            }
        }
        if (confirmExit) {
            AlertDialog(
                onDismissRequest = { confirmExit = false },
                title = { Text("Discard changes?") },
                text = { Text("Your edits have not been saved.") },
                confirmButton = { TextButton({ confirmExit = false; onClose() }) { Text("Discard") } },
                dismissButton = { TextButton({ confirmExit = false }) { Text("Keep editing") } }
            )
        }
    }
}

@Composable
private fun EditorBody(item: Img, st: EditState, onClose: () -> Unit, onSaved: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    var tool by remember { mutableStateOf(Tool.Adjust) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    var aspect by remember { mutableStateOf<Float?>(null) }
    var cropRect by remember { mutableStateOf(Rect.Zero) }
    var drawColor by remember { mutableStateOf(Color.Red) }
    var brush by remember { mutableFloatStateOf(0.012f) }
    var textEdit by remember { mutableStateOf<TextItem?>(null) }
    var textIsNew by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var pendingBytes by remember { mutableStateOf<ByteArray?>(null) }

    val imgRect = remember(box, st.bmp) {
        if (box.width == 0 || box.height == 0) Rect.Zero
        else fitRect(box.width.toFloat(), box.height.toFloat(), st.bmp.width, st.bmp.height)
    }
    val imageBitmap = remember(st.bmp) { st.bmp.asImageBitmap() }
    val colorFilter = ColorFilter.colorMatrix(CColorMatrix(st.colorMatrix().array))

    LaunchedEffect(tool, imgRect, aspect) {
        if (tool == Tool.Crop) cropRect = rectForAspect(imgRect, aspect)
    }

    fun toast(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show()

    suspend fun render(): Bitmap {
        val base = st.bmp
        val cm = if (st.colorIsIdentity()) null else st.colorMatrix()
        val strokes = st.strokes.toList()
        val texts = st.texts.toList()
        return withContext(Dispatchers.Default) {
            var b = base
            if (cm != null) b = applyColor(b, cm)
            if (strokes.isNotEmpty() || texts.isNotEmpty()) b = bakeOverlays(b, strokes, texts)
            b
        }
    }

    val writeLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { res ->
        val bytes = pendingBytes
        if (res.resultCode == Activity.RESULT_OK && bytes != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        ctx.contentResolver.openOutputStream(item.uri, "wt")?.use { it.write(bytes) }
                    }.isSuccess
                }
                toast(if (ok) "Original replaced" else "Save failed")
                if (ok) onSaved()
            }
        }
        pendingBytes = null
    }

    fun norm(o: Offset) = Offset(
        ((o.x - imgRect.left) / imgRect.width).coerceIn(0f, 1f),
        ((o.y - imgRect.top) / imgRect.height).coerceIn(0f, 1f)
    )

    Column(Modifier.fillMaxSize().systemBarsPadding()) {

        /* ---------- top bar ---------- */
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClose) { Icon(Icons.Default.Close, "Close") }
            Spacer(Modifier.weight(1f))
            IconButton({ st.undo() }, enabled = st.undoable) {
                Icon(Icons.AutoMirrored.Filled.Undo, "Undo")
            }
            Box {
                Button({ menu = true }, enabled = !saving) {
                    Icon(Icons.Default.Save, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (saving) "Saving…" else "Save")
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text("Save as copy") },
                        onClick = {
                            menu = false
                            scope.launch {
                                saving = true
                                val out = render()
                                val uri = withContext(Dispatchers.IO) {
                                    runCatching { saveCopy(ctx, out, item.name) }.getOrNull()
                                }
                                saving = false
                                if (uri != null) { toast("Saved to Pictures/Edited"); onSaved() }
                                else toast("Save failed")
                            }
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Replace original") },
                        onClick = {
                            menu = false
                            scope.launch {
                                saving = true
                                val out = render()
                                pendingBytes = withContext(Dispatchers.Default) { encode(out, item.name) }
                                saving = false
                                writeLauncher.launch(
                                    IntentSenderRequest.Builder(
                                        MediaStore.createWriteRequest(ctx.contentResolver, listOf(item.uri)).intentSender
                                    ).build()
                                )
                            }
                        }
                    )
                }
            }
            Spacer(Modifier.width(4.dp))
        }

        /* ---------- canvas ---------- */
        Box(Modifier.weight(1f).fillMaxWidth().onSizeChanged { box = it }) {
            Image(
                bitmap = imageBitmap,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                colorFilter = colorFilter,
                modifier = Modifier.fillMaxSize()
            )

            // strokes preview
            Canvas(Modifier.fillMaxSize()) {
                for (s in st.strokes) {
                    val pts = s.pts
                    if (pts.isEmpty()) continue
                    if (pts.size == 1) {
                        drawCircle(
                            s.color, radius = s.width * imgRect.width / 2f,
                            center = Offset(imgRect.left + pts[0].x * imgRect.width, imgRect.top + pts[0].y * imgRect.height)
                        )
                    } else {
                        val path = Path()
                        pts.forEachIndexed { i, o ->
                            val x = imgRect.left + o.x * imgRect.width
                            val y = imgRect.top + o.y * imgRect.height
                            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        drawPath(
                            path, s.color,
                            style = Stroke(s.width * imgRect.width, cap = StrokeCap.Round, join = StrokeJoin.Round)
                        )
                    }
                }
            }

            // texts
            for (t in st.texts) {
                Text(
                    t.text, color = t.color, fontWeight = FontWeight.Bold,
                    fontSize = with(density) { (t.size * imgRect.width).toSp() },
                    modifier = Modifier
                        .offset { IntOffset((imgRect.left + t.x * imgRect.width).roundToInt(), (imgRect.top + t.y * imgRect.height).roundToInt()) }
                        .then(
                            if (tool == Tool.Text) Modifier
                                .pointerInput(t, imgRect) {
                                    detectDragGestures { ch, d ->
                                        ch.consume()
                                        t.x = (t.x + d.x / imgRect.width).coerceIn(0f, 1f)
                                        t.y = (t.y + d.y / imgRect.height).coerceIn(0f, 1f)
                                    }
                                }
                                .pointerInput(t) { detectTapGestures { textIsNew = false; textEdit = t } }
                            else Modifier
                        )
                )
            }

            // tool overlays
            when (tool) {
                Tool.Crop -> if (imgRect != Rect.Zero) CropOverlay(imgRect, aspect, cropRect) { cropRect = it }
                Tool.Draw -> Box(
                    Modifier.fillMaxSize()
                        .pointerInput(imgRect, drawColor, brush) {
                            detectDragGestures(
                                onDragStart = { o ->
                                    val s = InkStroke(drawColor, brush)
                                    s.pts.add(norm(o))
                                    st.strokes.add(s)
                                }
                            ) { ch, _ ->
                                ch.consume()
                                st.strokes.lastOrNull()?.pts?.add(norm(ch.position))
                            }
                        }
                        .pointerInput(imgRect, drawColor, brush) {
                            detectTapGestures { o ->
                                val s = InkStroke(drawColor, brush)
                                s.pts.add(norm(o))
                                st.strokes.add(s)
                            }
                        }
                ) {}
                else -> {}
            }
        }

        /* ---------- tool panel ---------- */
        Column(Modifier.fillMaxWidth().background(Color(0xFF1E1E1E)).padding(horizontal = 12.dp, vertical = 8.dp)) {
            when (tool) {
                Tool.Crop -> {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val presets = listOf(
                            "Free" to null, "Original" to (st.bmp.width.toFloat() / st.bmp.height),
                            "1:1" to 1f, "4:3" to 4f / 3f, "3:4" to 3f / 4f,
                            "16:9" to 16f / 9f, "9:16" to 9f / 16f
                        )
                        presets.forEach { (label, a) ->
                            FilterChip(selected = aspect == a, onClick = { aspect = a }, label = { Text(label) })
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = {
                            st.commit()
                            val b = st.bmp
                            val sc = b.width / imgRect.width
                            val x = ((cropRect.left - imgRect.left) * sc).roundToInt().coerceIn(0, b.width - 1)
                            val y = ((cropRect.top - imgRect.top) * sc).roundToInt().coerceIn(0, b.height - 1)
                            val w = (cropRect.width * sc).roundToInt().coerceIn(1, b.width - x)
                            val h = (cropRect.height * sc).roundToInt().coerceIn(1, b.height - y)
                            st.push(Bitmap.createBitmap(b, x, y, w, h))
                            aspect = null
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Icon(Icons.Default.Check, null); Spacer(Modifier.width(6.dp)); Text("Apply crop") }
                }

                Tool.Rotate -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    IconLabel(Icons.Default.RotateLeft, "Left") {
                        st.commit(); st.push(transform(st.bmp, AMatrix().apply { postRotate(-90f) }))
                    }
                    IconLabel(Icons.Default.RotateRight, "Right") {
                        st.commit(); st.push(transform(st.bmp, AMatrix().apply { postRotate(90f) }))
                    }
                    IconLabel(Icons.Default.Flip, "Flip H") {
                        st.commit(); st.push(transform(st.bmp, AMatrix().apply { preScale(-1f, 1f) }))
                    }
                    IconLabel(Icons.Default.Flip, "Flip V", Modifier.rotate(90f)) {
                        st.commit(); st.push(transform(st.bmp, AMatrix().apply { preScale(1f, -1f) }))
                    }
                }

                Tool.Adjust -> {
                    LabeledSlider("Brightness", st.brightness, -1f..1f) { st.brightness = it }
                    LabeledSlider("Contrast", st.contrast, 0.5f..1.5f) { st.contrast = it }
                    LabeledSlider("Saturation", st.saturation, 0f..2f) { st.saturation = it }
                    LabeledSlider("Warmth", st.warmth, -1f..1f) { st.warmth = it }
                    TextButton({ st.resetColor() }, Modifier.align(Alignment.End)) { Text("Reset") }
                }

                Tool.Filters -> Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FILTERS.forEachIndexed { i, f ->
                        val cf = f.m?.let { ColorFilter.colorMatrix(CColorMatrix(it)) }
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.clickable { st.filter = i }
                        ) {
                            Image(
                                bitmap = imageBitmap, contentDescription = f.name,
                                contentScale = ContentScale.Crop, colorFilter = cf,
                                modifier = Modifier.size(68.dp).clip(RoundedCornerShape(8.dp))
                                    .then(
                                        if (st.filter == i) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(8.dp))
                                        else Modifier
                                    )
                            )
                            Text(f.name, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                Tool.Draw -> {
                    ColorDots(drawColor) { drawColor = it }
                    LabeledSlider("Brush size", brush, 0.004f..0.04f) { brush = it }
                }

                Tool.Text -> Row(
                    Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Drag text to move · tap to edit", style = MaterialTheme.typography.bodySmall)
                    Button({
                        textIsNew = true
                        textEdit = TextItem("", 0.1f, 0.4f, Color.White, 0.08f)
                    }) { Icon(Icons.Default.Add, null); Spacer(Modifier.width(4.dp)); Text("Add text") }
                }
            }
        }

        /* ---------- tool selector ---------- */
        Row(
            Modifier.fillMaxWidth().background(Color(0xFF181818)).horizontalScroll(rememberScrollState())
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            Tool.values().forEach { t ->
                val icon = when (t) {
                    Tool.Crop -> Icons.Default.Crop
                    Tool.Rotate -> Icons.Default.RotateRight
                    Tool.Adjust -> Icons.Default.Tune
                    Tool.Filters -> Icons.Default.PhotoFilter
                    Tool.Draw -> Icons.Default.Brush
                    Tool.Text -> Icons.Default.TextFields
                }
                val sel = tool == t
                Column(
                    Modifier.clickable { tool = t }.padding(horizontal = 14.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(icon, t.label, tint = if (sel) MaterialTheme.colorScheme.primary else Color.LightGray)
                    Text(
                        t.label, style = MaterialTheme.typography.labelSmall,
                        color = if (sel) MaterialTheme.colorScheme.primary else Color.LightGray
                    )
                }
            }
        }
    }

    /* ---------- text dialog ---------- */
    textEdit?.let { t ->
        var value by remember(t) { mutableStateOf(t.text) }
        AlertDialog(
            onDismissRequest = { textEdit = null },
            title = { Text(if (textIsNew) "Add text" else "Edit text") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(value, { value = it; t.text = it }, singleLine = true)
                    ColorDots(t.color) { t.color = it }
                    LabeledSlider("Size", t.size, 0.03f..0.2f) { t.size = it }
                }
            },
            confirmButton = {
                TextButton({
                    if (textIsNew && t.text.isNotBlank()) st.texts.add(t)
                    textEdit = null
                }) { Text("OK") }
            },
            dismissButton = {
                Row {
                    if (!textIsNew) TextButton({ st.texts.remove(t); textEdit = null }) { Text("Delete") }
                    TextButton({ textEdit = null }) { Text("Cancel") }
                }
            }
        )
    }
}

/* ================================================================== */
/* Small UI pieces                                                     */
/* ================================================================== */

@Composable
private fun IconLabel(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    iconModifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        Modifier.clickable(onClick = onClick).padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, label, iconModifier)
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(88.dp), style = MaterialTheme.typography.bodySmall)
        Slider(value, onChange, valueRange = range, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun ColorDots(selected: Color, onPick: (Color) -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        PALETTE.forEach { c ->
            Box(
                Modifier.size(30.dp).clip(CircleShape).background(c)
                    .border(if (c == selected) 3.dp else 1.dp, if (c == selected) Color(0xFF80CBC4) else Color.Gray, CircleShape)
                    .clickable { onPick(c) }
            )
        }
    }
}

@Composable
private fun CropOverlay(imgRect: Rect, aspect: Float?, rect: Rect, onRect: (Rect) -> Unit) {
    val r by rememberUpdatedState(rect)
    val bounds by rememberUpdatedState(imgRect)
    val asp by rememberUpdatedState(aspect)
    val density = LocalDensity.current
    val hit = with(density) { 40.dp.toPx() }
    val minSize = with(density) { 48.dp.toPx() }
    var active by remember { mutableIntStateOf(-1) }   // 0..3 corners, 4 move

    Canvas(
        Modifier.fillMaxSize().pointerInput(Unit) {
            detectDragGestures(
                onDragStart = { o ->
                    val c = r
                    val corners = listOf(c.topLeft, c.topRight, c.bottomLeft, c.bottomRight)
                    val h = corners.indexOfFirst { (it - o).getDistance() < hit }
                    active = if (h >= 0) h else if (c.contains(o)) 4 else -1
                },
                onDragEnd = { active = -1 },
                onDragCancel = { active = -1 }
            ) { change, drag ->
                change.consume()
                when (active) {
                    4 -> onRect(moveRect(r, drag, bounds))
                    in 0..3 -> onRect(resizeRect(active, change.position, r, bounds, asp, minSize))
                }
            }
        }
    ) {
        val dim = Color(0x99000000)
        drawRect(dim, Offset(imgRect.left, imgRect.top), Size(imgRect.width, rect.top - imgRect.top))
        drawRect(dim, Offset(imgRect.left, rect.bottom), Size(imgRect.width, imgRect.bottom - rect.bottom))
        drawRect(dim, Offset(imgRect.left, rect.top), Size(rect.left - imgRect.left, rect.height))
        drawRect(dim, Offset(rect.right, rect.top), Size(imgRect.right - rect.right, rect.height))
        drawRect(Color.White, rect.topLeft, rect.size, style = Stroke(2.dp.toPx()))
        val gridColor = Color(0x88FFFFFF)
        for (i in 1..2) {
            val gx = rect.left + rect.width * i / 3f
            val gy = rect.top + rect.height * i / 3f
            drawLine(gridColor, Offset(gx, rect.top), Offset(gx, rect.bottom), 1.dp.toPx())
            drawLine(gridColor, Offset(rect.left, gy), Offset(rect.right, gy), 1.dp.toPx())
        }
        listOf(rect.topLeft, rect.topRight, rect.bottomLeft, rect.bottomRight).forEach {
            drawCircle(Color.White, 9.dp.toPx(), it)
        }
    }
}
