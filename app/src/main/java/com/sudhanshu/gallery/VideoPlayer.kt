package com.sudhanshu.gallery

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioManager
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.delay
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

fun fmtTime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

tailrec fun Context.findActivity(): Activity = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> throw IllegalStateException("No activity")
}

private class ScaleOpt(val label: String, val action: (MediaPlayer) -> Unit)

private val SCALE_OPTS = listOf(
    ScaleOpt("Best fit") { it.setVideoScale(MediaPlayer.ScaleType.SURFACE_BEST_FIT) },
    ScaleOpt("Fill screen (crop edges)") { it.setVideoScale(MediaPlayer.ScaleType.SURFACE_FIT_SCREEN) },
    ScaleOpt("Stretch to screen") { it.setVideoScale(MediaPlayer.ScaleType.SURFACE_FILL) },
    ScaleOpt("16:9") { it.setVideoScale(MediaPlayer.ScaleType.SURFACE_16_9) },
    ScaleOpt("4:3") { it.setVideoScale(MediaPlayer.ScaleType.SURFACE_4_3) },
    ScaleOpt("21:9") { it.setAspectRatio("21:9"); it.setScale(0f) },
    ScaleOpt("1:1") { it.setAspectRatio("1:1"); it.setScale(0f) },
    ScaleOpt("Original size (100%)") { it.setVideoScale(MediaPlayer.ScaleType.SURFACE_ORIGINAL) }
)

private val SPEEDS = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f)

private fun displayName(ctx: Context, uri: Uri): String {
    ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) return it.getString(0) ?: "file"
    }
    return "file"
}

@Composable
fun VideoPlayerScreen(items: List<Img>, start: Int, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val activity = remember { ctx.findActivity() }
    val window = activity.window

    val libVLC = remember { LibVLC(ctx, arrayListOf("--no-drop-late-frames", "--no-skip-frames")) }
    val mp = remember { MediaPlayer(libVLC) }
    val fdHolder = remember { arrayOfNulls<ParcelFileDescriptor>(1) }
    val audio = remember { ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    var index by remember { mutableIntStateOf(start.coerceIn(0, items.lastIndex)) }
    var isPlaying by remember { mutableStateOf(true) }
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(0L) }
    var scrubbing by remember { mutableStateOf(false) }
    var scrubPos by remember { mutableLongStateOf(0L) }
    var controls by remember { mutableStateOf(true) }
    var touchStamp by remember { mutableLongStateOf(0L) }
    var hud by remember { mutableStateOf<String?>(null) }
    var hudStamp by remember { mutableIntStateOf(0) }
    var dialog by remember { mutableIntStateOf(0) }   // 0 none, 1 audio, 2 subtitles, 3 aspect, 4 speed
    var scaleIdx by remember { mutableIntStateOf(0) }
    var speed by remember { mutableFloatStateOf(1f) }
    var slaveType by remember { mutableIntStateOf(IMedia.Slave.Type.Subtitle) }

    var brightness by remember {
        val cur = window.attributes.screenBrightness
        mutableFloatStateOf(
            if (cur >= 0f) cur
            else Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f
        )
    }
    var volLevel by remember {   // 0..1 = system volume, 1..2 = boost (VLC software gain)
        mutableFloatStateOf(
            audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() /
                audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        )
    }

    fun showHud(s: String) { hud = s; hudStamp++ }

    fun applyBrightness(b: Float) {
        brightness = b.coerceIn(0.02f, 1f)
        val lp = window.attributes
        lp.screenBrightness = brightness
        window.attributes = lp
    }

    fun applyVolume(l: Float) {
        val lv = l.coerceIn(0f, 2f)
        volLevel = lv
        val maxV = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, (min(lv, 1f) * maxV).roundToInt(), 0)
        mp.setVolume(if (lv > 1f) (lv * 100).toInt() else 100)
    }

    fun seekTo(ms: Long) {
        val t = ms.coerceIn(0L, if (dur > 0) dur else Long.MAX_VALUE)
        mp.setTime(t)
        pos = t
    }

    fun toggleOrientation() {
        val land = ctx.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        activity.requestedOrientation =
            if (land) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    val pickSlave = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                val f = File(ctx.cacheDir, "ext_${System.currentTimeMillis()}_${displayName(ctx, uri)}")
                ctx.contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
                mp.addSlave(slaveType, Uri.fromFile(f), true)
                showHud(if (slaveType == IMedia.Slave.Type.Subtitle) "Subtitle loaded" else "Audio loaded")
            }.onFailure { Toast.makeText(ctx, "Couldn't load that file", Toast.LENGTH_SHORT).show() }
        }
    }

    /* ---- window / system setup ---- */
    DisposableEffect(Unit) {
        val ctrl = WindowCompat.getInsetsController(window, window.decorView)
        ctrl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctrl.hide(WindowInsetsCompat.Type.systemBars())
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            ctrl.show(WindowInsetsCompat.Type.systemBars())
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            val lp = window.attributes
            lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            window.attributes = lp
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            runCatching {
                mp.setEventListener(null)
                mp.stop()
                mp.detachViews()
                mp.release()
                libVLC.release()
                fdHolder[0]?.close()
            }
        }
    }

    /* ---- player events ---- */
    LaunchedEffect(Unit) {
        mp.setEventListener(MediaPlayer.EventListener { e ->
            when (e.type) {
                MediaPlayer.Event.Playing -> isPlaying = true
                MediaPlayer.Event.Paused -> isPlaying = false
                MediaPlayer.Event.Stopped -> isPlaying = false
                MediaPlayer.Event.EndReached -> {
                    if (index < items.lastIndex) index++
                    else { isPlaying = false; controls = true }
                }
                MediaPlayer.Event.EncounteredError ->
                    Toast.makeText(ctx, "This file can't be played", Toast.LENGTH_SHORT).show()
            }
        })
    }

    /* ---- open the current video ---- */
    LaunchedEffect(index) {
        val item = items[index]
        try {
            fdHolder[0]?.close()
            val p = ctx.contentResolver.openFileDescriptor(item.uri, "r")
                ?: throw IllegalStateException("cannot open")
            fdHolder[0] = p
            val media = Media(libVLC, p.fileDescriptor)
            media.setHWDecoderEnabled(true, false)
            mp.setMedia(media)
            media.release()
            mp.play()
            mp.setRate(speed)
            SCALE_OPTS[scaleIdx].action(mp)
            pos = 0L
            activity.requestedOrientation = when {
                item.width > item.height -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                item.width > 0 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        } catch (e: Exception) {
            Toast.makeText(ctx, "Couldn't open this video", Toast.LENGTH_SHORT).show()
        }
    }

    /* ---- position polling (keeps the seek bar in sync) ---- */
    LaunchedEffect(Unit) {
        while (true) {
            if (!scrubbing) {
                runCatching {
                    pos = mp.time.coerceAtLeast(0L)
                    dur = mp.length.coerceAtLeast(0L)
                }
            }
            delay(250)
        }
    }

    LaunchedEffect(hudStamp) {
        if (hud != null) { delay(900); hud = null }
    }

    LaunchedEffect(controls, touchStamp, isPlaying, dialog, scrubbing) {
        if (controls && isPlaying && dialog == 0 && !scrubbing) {
            delay(4000)
            controls = false
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { mp.pause() }
    BackHandler { onClose() }

    /* ================================ UI ================================ */
    Box(Modifier.fillMaxSize().background(Color.Black)) {

        AndroidView(
            factory = { c -> VLCVideoLayout(c).also { mp.attachViews(it, null, true, false) } },
            modifier = Modifier.fillMaxSize()
        )

        // gesture layer: tap / double-tap seek / swipe seek / brightness / volume
        Box(
            Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { controls = !controls; touchStamp = System.currentTimeMillis() },
                        onDoubleTap = { o ->
                            if (o.x < size.width / 2f) { mp.setTime((mp.time - 10_000).coerceAtLeast(0)); showHud("⏪ -10s") }
                            else { mp.setTime(mp.time + 10_000); showHud("+10s ⏩") }
                        }
                    )
                }
                .pointerInput(Unit) {
                    var mode = 0            // 1 brightness, 2 volume, 3 seek
                    var startX = 0f
                    var total = androidx.compose.ui.geometry.Offset.Zero
                    var startPos = 0L
                    var target = 0L
                    detectDragGestures(
                        onDragStart = { o ->
                            startX = o.x; total = androidx.compose.ui.geometry.Offset.Zero
                            mode = 0; startPos = mp.time; target = startPos
                        },
                        onDragEnd = { if (mode == 3) seekTo(target); mode = 0 },
                        onDragCancel = { mode = 0 }
                    ) { change, d ->
                        change.consume()
                        total += d
                        if (mode == 0 && total.getDistance() > 24f) {
                            mode = if (abs(total.x) > abs(total.y)) 3
                            else if (startX < size.width / 2f) 1 else 2
                        }
                        when (mode) {
                            1 -> {
                                applyBrightness(brightness - d.y / size.height * 1.5f)
                                showHud("Brightness ${(brightness * 100).roundToInt()}%")
                            }
                            2 -> {
                                applyVolume(volLevel - d.y / size.height * 1.8f)
                                showHud("Volume ${(volLevel * 100).roundToInt()}%")
                            }
                            3 -> {
                                val len = mp.length
                                target = (startPos + (total.x / size.width * 120_000f).toLong())
                                    .coerceIn(0L, if (len > 0) len else Long.MAX_VALUE)
                                pos = target
                                showHud("${fmtTime(target)} / ${fmtTime(len)}")
                            }
                        }
                    }
                }
        )

        // HUD
        hud?.let {
            Text(
                it, color = Color.White,
                modifier = Modifier.align(Alignment.Center)
                    .background(Color(0xAA000000), RoundedCornerShape(12.dp))
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                style = MaterialTheme.typography.titleMedium
            )
        }

        if (controls) {
            // top bar
            Row(
                Modifier.align(Alignment.TopStart).fillMaxWidth()
                    .background(Color(0x99000000)).statusBarsPadding().padding(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
                Column(Modifier.weight(1f)) {
                    Text(items[index].name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${index + 1}/${items.size}", color = Color.LightGray,
                        style = MaterialTheme.typography.bodySmall)
                }
            }

            // bottom controls
            Column(
                Modifier.align(Alignment.BottomStart).fillMaxWidth()
                    .background(Color(0x99000000)).navigationBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp)
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            touchStamp = System.currentTimeMillis()
                        }
                    }
            ) {
                // seek bar
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(fmtTime(if (scrubbing) scrubPos else pos), color = Color.White,
                        style = MaterialTheme.typography.bodySmall)
                    Slider(
                        value = (if (scrubbing) scrubPos else pos).toFloat().coerceAtMost(max(dur, 1L).toFloat()),
                        onValueChange = { scrubbing = true; scrubPos = it.toLong() },
                        onValueChangeFinished = { seekTo(scrubPos); scrubbing = false },
                        valueRange = 0f..max(dur, 1L).toFloat(),
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White, activeTrackColor = Color.White,
                            inactiveTrackColor = Color(0x55FFFFFF)
                        ),
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                    )
                    Text(fmtTime(dur), color = Color.White, style = MaterialTheme.typography.bodySmall)
                }
                // transport
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton({ if (index > 0) index-- }, enabled = index > 0) {
                        Icon(Icons.Default.SkipPrevious, "Previous", tint = Color.White)
                    }
                    IconButton({ seekTo(mp.time - 10_000) }) {
                        Icon(Icons.Default.Replay10, "Back 10s", tint = Color.White)
                    }
                    IconButton({ if (isPlaying) mp.pause() else mp.play() }, Modifier.size(60.dp)) {
                        Icon(
                            if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            "Play/Pause", tint = Color.White, modifier = Modifier.size(44.dp)
                        )
                    }
                    IconButton({ seekTo(mp.time + 10_000) }) {
                        Icon(Icons.Default.Forward10, "Forward 10s", tint = Color.White)
                    }
                    IconButton({ if (index < items.lastIndex) index++ }, enabled = index < items.lastIndex) {
                        Icon(Icons.Default.SkipNext, "Next", tint = Color.White)
                    }
                }
                // options
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    IconButton({ dialog = 1 }) { Icon(Icons.Default.Audiotrack, "Audio track", tint = Color.White) }
                    IconButton({ dialog = 2 }) { Icon(Icons.Default.Subtitles, "Subtitles", tint = Color.White) }
                    IconButton({ dialog = 3 }) { Icon(Icons.Default.AspectRatio, "Resize", tint = Color.White) }
                    IconButton({ dialog = 4 }) { Icon(Icons.Default.Speed, "Speed", tint = Color.White) }
                    IconButton({ toggleOrientation() }) {
                        Icon(Icons.Default.ScreenRotation, "Rotate", tint = Color.White)
                    }
                }
            }
        }
    }

    /* ---- dialogs ---- */
    when (dialog) {
        1 -> {
            val tracks = remember { mp.audioTracks?.toList().orEmpty() }
            val cur = mp.audioTrack
            ChoiceDialog(
                title = "Audio track / language",
                options = tracks.map { it.name } + "＋ Load external audio file…",
                selected = tracks.indexOfFirst { it.id == cur },
                onPick = { i ->
                    if (i < tracks.size) {
                        mp.setAudioTrack(tracks[i].id)
                        showHud("Audio: ${tracks[i].name}")
                    } else {
                        slaveType = IMedia.Slave.Type.Audio
                        pickSlave.launch(arrayOf("*/*"))
                    }
                    dialog = 0
                },
                onDismiss = { dialog = 0 }
            )
        }
        2 -> {
            val tracks = remember { mp.spuTracks?.toList().orEmpty() }
            val cur = mp.spuTrack
            ChoiceDialog(
                title = "Subtitles",
                options = tracks.map { it.name } + "＋ Load subtitle file…",
                selected = tracks.indexOfFirst { it.id == cur },
                onPick = { i ->
                    if (i < tracks.size) {
                        mp.setSpuTrack(tracks[i].id)
                        showHud("Subtitles: ${tracks[i].name}")
                    } else {
                        slaveType = IMedia.Slave.Type.Subtitle
                        pickSlave.launch(arrayOf("*/*"))
                    }
                    dialog = 0
                },
                onDismiss = { dialog = 0 }
            )
        }
        3 -> ChoiceDialog(
            title = "Resize video",
            options = SCALE_OPTS.map { it.label },
            selected = scaleIdx,
            onPick = { i -> scaleIdx = i; SCALE_OPTS[i].action(mp); showHud(SCALE_OPTS[i].label); dialog = 0 },
            onDismiss = { dialog = 0 }
        )
        4 -> ChoiceDialog(
            title = "Playback speed",
            options = SPEEDS.map { "${it}x" },
            selected = SPEEDS.indexOf(speed),
            onPick = { i -> speed = SPEEDS[i]; mp.setRate(speed); showHud("Speed ${speed}x"); dialog = 0 },
            onDismiss = { dialog = 0 }
        )
    }
}

@Composable
private fun ChoiceDialog(
    title: String,
    options: List<String>,
    selected: Int,
    onPick: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                options.forEachIndexed { i, o ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onPick(i) }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = i == selected, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(o)
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Close") } }
    )
}
