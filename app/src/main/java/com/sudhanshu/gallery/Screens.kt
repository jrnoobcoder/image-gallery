package com.sudhanshu.gallery

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.text.format.Formatter
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/* ------------------------------------------------------------------ */
/* Permission gate                                                     */
/* ------------------------------------------------------------------ */

@Composable
fun Root(vm: GalleryViewModel) {
    val ctx = LocalContext.current
    val perms = if (Build.VERSION.SDK_INT >= 33)
        arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

    fun hasAll() = perms.all {
        ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED
    }

    var granted by remember { mutableStateOf(hasAll()) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = hasAll()
    }
    LaunchedEffect(Unit) { if (!granted) launcher.launch(perms) }

    if (granted) {
        LaunchedEffect(Unit) { vm.refresh() }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }
        GalleryApp(vm)
    } else {
        Column(
            Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("Allow access to all photos and videos so the gallery can show everything on your phone.")
            Spacer(Modifier.height(16.dp))
            Button(onClick = { launcher.launch(perms) }) { Text("Grant access") }
        }
    }
}

/* ------------------------------------------------------------------ */
/* Main screen                                                         */
/* ------------------------------------------------------------------ */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryApp(vm: GalleryViewModel) {
    val ctx = LocalContext.current
    var tab by remember { mutableIntStateOf(0) }       // 0 Photos, 1 Videos, 2 Albums, 3 Bin
    var album by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var openKey by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<Img?>(null) }
    var info by remember { mutableStateOf<Img?>(null) }

    val inTrash = tab == 3
    val base = if (inTrash) vm.trash else vm.items
    val source: List<Img> = when {
        tab == 0 -> base.filter { !it.isVideo }
        tab == 1 -> base.filter { it.isVideo }
        tab == 2 && album != null -> base.filter { it.album == album }
        else -> base
    }
    val showAlbumList = tab == 2 && album == null

    val actionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) {
        selected = emptySet()
        openKey = null
        vm.refresh()
    }
    fun run(sender: IntentSender) =
        actionLauncher.launch(IntentSenderRequest.Builder(sender).build())

    fun itemsOf(keys: Set<String>) = source.filter { it.key in keys }
    val doTrash: (List<Img>) -> Unit = { run(MediaRepo.trash(ctx, it.map { i -> i.uri }, true)) }
    val doRestore: (List<Img>) -> Unit = { run(MediaRepo.trash(ctx, it.map { i -> i.uri }, false)) }
    val doDelete: (List<Img>) -> Unit = { run(MediaRepo.deleteForever(ctx, it.map { i -> i.uri })) }

    BackHandler(tab == 2 && album != null) { album = null }
    BackHandler(selected.isNotEmpty()) { selected = emptySet() }
    BackHandler(openKey != null) { openKey = null }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            topBar = {
                if (selected.isNotEmpty()) {
                    TopAppBar(
                        title = { Text("${selected.size} selected") },
                        navigationIcon = {
                            IconButton({ selected = emptySet() }) { Icon(Icons.Default.Close, "Cancel") }
                        },
                        actions = {
                            IconButton({ selected = source.map { it.key }.toSet() }) {
                                Icon(Icons.Default.SelectAll, "Select all")
                            }
                            if (!inTrash) IconButton({ share(ctx, itemsOf(selected)) }) {
                                Icon(Icons.Default.Share, "Share")
                            }
                            if (inTrash) IconButton({ doRestore(itemsOf(selected)) }) {
                                Icon(Icons.Default.Restore, "Restore")
                            } else IconButton({ doTrash(itemsOf(selected)) }) {
                                Icon(Icons.Default.Delete, "Move to recycle bin")
                            }
                            IconButton({ doDelete(itemsOf(selected)) }) {
                                Icon(Icons.Default.DeleteForever, "Delete permanently")
                            }
                        }
                    )
                } else {
                    TopAppBar(
                        title = {
                            Text(
                                when (tab) {
                                    0 -> "Photos"
                                    1 -> "Videos"
                                    2 -> album ?: "Albums"
                                    else -> "Recycle bin"
                                }
                            )
                        },
                        navigationIcon = {
                            if (tab == 2 && album != null) IconButton({ album = null }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                            }
                        },
                        actions = {
                            if (inTrash && vm.trash.isNotEmpty()) {
                                IconButton({ doDelete(vm.trash) }) {
                                    Icon(Icons.Default.DeleteForever, "Empty recycle bin")
                                }
                            }
                        }
                    )
                }
            },
            bottomBar = {
                NavigationBar {
                    NavigationBarItem(tab == 0, { tab = 0; selected = emptySet() },
                        { Icon(Icons.Default.PhotoLibrary, null) }, label = { Text("Photos") })
                    NavigationBarItem(tab == 1, { tab = 1; selected = emptySet() },
                        { Icon(Icons.Default.VideoLibrary, null) }, label = { Text("Videos") })
                    NavigationBarItem(tab == 2, { tab = 2; selected = emptySet() },
                        { Icon(Icons.Default.PhotoAlbum, null) }, label = { Text("Albums") })
                    NavigationBarItem(tab == 3, { tab = 3; selected = emptySet() },
                        { Icon(Icons.Default.Delete, null) }, label = { Text("Bin") })
                }
            }
        ) { pad ->
            Column(Modifier.padding(pad).fillMaxSize()) {
                if (inTrash) {
                    Text(
                        "Items in the bin are removed automatically after about 30 days.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                    )
                }
                when {
                    showAlbumList -> AlbumGrid(vm.items) { album = it }
                    source.isEmpty() -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                        Text(
                            if (vm.loading) "Loading…"
                            else if (inTrash) "Recycle bin is empty"
                            else if (tab == 1) "No videos found" else "No photos found"
                        )
                    }
                    else -> PhotoGrid(
                        items = source,
                        selected = selected,
                        onOpen = { i ->
                            val k = source[i].key
                            if (selected.isNotEmpty()) {
                                selected = if (k in selected) selected - k else selected + k
                            } else openKey = k
                        },
                        onLong = { i ->
                            val k = source[i].key
                            selected = if (k in selected) selected - k else selected + k
                        }
                    )
                }
            }
        }

        val opened = source.firstOrNull { it.key == openKey }
        if (opened != null) {
            if (opened.isVideo) {
                val vids = source.filter { it.isVideo }
                VideoPlayerScreen(
                    items = vids,
                    start = vids.indexOfFirst { it.key == opened.key }.coerceAtLeast(0),
                    onClose = { openKey = null }
                )
            } else {
                val imgs = source.filter { !it.isVideo }
                Viewer(
                    items = imgs,
                    start = imgs.indexOfFirst { it.key == opened.key }.coerceAtLeast(0),
                    inTrash = inTrash,
                    onClose = { openKey = null },
                    onShare = { share(ctx, listOf(it)) },
                    onEdit = { editing = it },
                    onInfo = { info = it },
                    onTrash = { doTrash(listOf(it)) },
                    onRestore = { doRestore(listOf(it)) },
                    onDelete = { doDelete(listOf(it)) }
                )
            }
        }

        editing?.let { e ->
            EditorScreen(
                item = e,
                onClose = { editing = null },
                onSaved = { editing = null; vm.refresh() }
            )
        }
    }

    info?.let { i ->
        AlertDialog(
            onDismissRequest = { info = null },
            confirmButton = { TextButton({ info = null }) { Text("Close") } },
            title = { Text("Details") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    InfoRow("Name", i.name)
                    InfoRow("Album", i.album)
                    InfoRow("Date", DateFormat.getDateTimeInstance().format(Date(i.taken)))
                    InfoRow("Size", Formatter.formatFileSize(ctx, i.size))
                    if (i.width > 0) InfoRow("Resolution", "${i.width} × ${i.height}")
                    if (i.isVideo) InfoRow("Duration", fmtTime(i.duration))
                }
            }
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

/* ------------------------------------------------------------------ */
/* Grids                                                               */
/* ------------------------------------------------------------------ */

@Composable
fun PhotoGrid(
    items: List<Img>,
    selected: Set<String>,
    onOpen: (Int) -> Unit,
    onLong: (Int) -> Unit
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(110.dp),
        contentPadding = PaddingValues(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        itemsIndexed(items, key = { _, it -> it.key }) { i, img ->
            Thumb(img, img.key in selected, { onOpen(i) }, { onLong(i) })
        }
    }
}

@Composable
fun MediaThumb(img: Img, px: Int, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    if (img.isVideo) {
        val bmp by produceState<ImageBitmap?>(null, img.uri) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    ctx.contentResolver.loadThumbnail(img.uri, Size(px, px), null).asImageBitmap()
                }.getOrNull()
            }
        }
        Box(modifier.background(Color.DarkGray)) {
            bmp?.let {
                Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
        }
    } else {
        val req = remember(img.uri) {
            ImageRequest.Builder(ctx).data(img.uri).size(px).crossfade(true).build()
        }
        AsyncImage(
            model = req, contentDescription = img.name,
            contentScale = ContentScale.Crop, modifier = modifier
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Thumb(img: Img, selected: Boolean, onClick: () -> Unit, onLong: () -> Unit) {
    Box(Modifier.aspectRatio(1f).combinedClickable(onClick = onClick, onLongClick = onLong)) {
        MediaThumb(
            img, 320,
            Modifier.fillMaxSize().then(
                if (selected) Modifier.padding(12.dp).clip(RoundedCornerShape(8.dp)) else Modifier
            )
        )
        if (img.isVideo) {
            Row(
                Modifier.align(Alignment.BottomStart).padding(4.dp)
                    .background(Color(0x99000000), RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.PlayArrow, null, tint = Color.White, modifier = Modifier.size(14.dp))
                Text(fmtTime(img.duration), color = Color.White, fontSize = 11.sp)
            }
        }
        if (selected) {
            Icon(
                Icons.Default.CheckCircle, null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.TopStart).padding(4.dp)
            )
        }
    }
}

@Composable
fun AlbumGrid(all: List<Img>, onOpen: (String) -> Unit) {
    val groups = remember(all) { all.groupBy { it.album }.toList().sortedBy { it.first.lowercase() } }
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        contentPadding = PaddingValues(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        items(groups, key = { it.first }) { (name, list) ->
            Column(Modifier.clickable { onOpen(name) }) {
                MediaThumb(
                    list.first(), 400,
                    Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp))
                )
                Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 4.dp))
                Text("${list.size} items", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/* ------------------------------------------------------------------ */
/* Full-screen image viewer                                            */
/* ------------------------------------------------------------------ */

@Composable
fun Viewer(
    items: List<Img>,
    start: Int,
    inTrash: Boolean,
    onClose: () -> Unit,
    onShare: (Img) -> Unit,
    onEdit: (Img) -> Unit,
    onInfo: (Img) -> Unit,
    onTrash: (Img) -> Unit,
    onRestore: (Img) -> Unit,
    onDelete: (Img) -> Unit
) {
    val pager = rememberPagerState(initialPage = start.coerceIn(0, items.lastIndex)) { items.size }
    var zoomed by remember { mutableStateOf(false) }
    var chrome by remember { mutableStateOf(true) }
    val cur = items[pager.currentPage.coerceIn(0, items.lastIndex)]

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(
            state = pager,
            userScrollEnabled = !zoomed,
            key = { items[it].key },
            modifier = Modifier.fillMaxSize()
        ) { p ->
            ZoomImage(items[p], onZoom = { zoomed = it }, onTap = { chrome = !chrome })
        }
        if (chrome) {
            Row(
                Modifier.align(Alignment.TopStart).fillMaxWidth()
                    .background(Color(0x99000000)).statusBarsPadding().padding(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClose) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
                }
                Column(Modifier.weight(1f)) {
                    Text(cur.name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${cur.album} • ${pager.currentPage + 1}/${items.size}",
                        color = Color.LightGray, style = MaterialTheme.typography.bodySmall
                    )
                }
            }
            Row(
                Modifier.align(Alignment.BottomStart).fillMaxWidth()
                    .background(Color(0x99000000)).navigationBarsPadding().padding(8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                if (!inTrash) IconButton({ onShare(cur) }) {
                    Icon(Icons.Default.Share, "Share", tint = Color.White)
                }
                if (!inTrash) IconButton({ onEdit(cur) }) {
                    Icon(Icons.Default.Edit, "Edit", tint = Color.White)
                }
                IconButton({ onInfo(cur) }) {
                    Icon(Icons.Default.Info, "Details", tint = Color.White)
                }
                if (inTrash) IconButton({ onRestore(cur) }) {
                    Icon(Icons.Default.Restore, "Restore", tint = Color.White)
                } else IconButton({ onTrash(cur) }) {
                    Icon(Icons.Default.Delete, "Move to recycle bin", tint = Color.White)
                }
                IconButton({ onDelete(cur) }) {
                    Icon(Icons.Default.DeleteForever, "Delete permanently", tint = Color.White)
                }
            }
        }
    }
}

@Composable
fun ZoomImage(img: Img, onZoom: (Boolean) -> Unit, onTap: () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var off by remember { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(IntSize.Zero) }

    fun clamp(o: Offset, s: Float): Offset {
        val mx = box.width * (s - 1f) / 2f
        val my = box.height * (s - 1f) / 2f
        return Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
    }

    AsyncImage(
        model = img.uri,
        contentDescription = img.name,
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { box = it }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = {
                        if (scale > 1f) { scale = 1f; off = Offset.Zero } else scale = 2.5f
                        onZoom(scale > 1f)
                    }
                )
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val ev = awaitPointerEvent()
                        if (ev.changes.size > 1 || scale > 1f) {
                            scale = (scale * ev.calculateZoom()).coerceIn(1f, 6f)
                            off = if (scale > 1f) clamp(off + ev.calculatePan(), scale) else Offset.Zero
                            onZoom(scale > 1f)
                            ev.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (ev.changes.any { it.pressed })
                }
            }
            .graphicsLayer(
                scaleX = scale, scaleY = scale,
                translationX = off.x, translationY = off.y
            )
    )
}

/* ------------------------------------------------------------------ */

fun share(ctx: Context, items: List<Img>) {
    if (items.isEmpty()) return
    val uris = items.map { it.uri }
    val mime = when {
        items.all { it.isVideo } -> "video/*"
        items.none { it.isVideo } -> "image/*"
        else -> "*/*"
    }
    val i = if (uris.size == 1)
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
    else
        Intent(Intent.ACTION_SEND_MULTIPLE)
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    i.type = mime
    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(i, "Share"))
}
