package com.sudhanshu.gallery

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import coil.compose.AsyncImage
import coil.request.ImageRequest

/* ------------------------------------------------------------------ */
/* Permission gate                                                     */
/* ------------------------------------------------------------------ */

@Composable
fun Root(vm: GalleryViewModel) {
    val ctx = LocalContext.current
    val perm = if (Build.VERSION.SDK_INT >= 33)
        Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
    }
    LaunchedEffect(Unit) { if (!granted) launcher.launch(perm) }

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
            Text("Allow access to all photos so the gallery can show every image on your phone.")
            Spacer(Modifier.height(16.dp))
            Button(onClick = { launcher.launch(perm) }) { Text("Grant access") }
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
    var tab by remember { mutableIntStateOf(0) }            // 0 Photos, 1 Albums, 2 Recycle bin
    var album by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf(setOf<Long>()) }
    var viewer by remember { mutableStateOf<Int?>(null) }

    val inTrash = tab == 2
    val source: List<Img> = when {
        inTrash -> vm.trash
        tab == 1 && album != null -> vm.images.filter { it.album == album }
        else -> vm.images
    }
    val showAlbumList = tab == 1 && album == null

    val actionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) {
        selected = emptySet()
        viewer = null
        vm.refresh()
    }
    fun run(sender: IntentSender) =
        actionLauncher.launch(IntentSenderRequest.Builder(sender).build())

    fun urisOf(ids: Set<Long>) = source.filter { it.id in ids }.map { it.uri }

    val doTrash: (List<Uri>) -> Unit = { run(MediaRepo.trash(ctx, it, true)) }
    val doRestore: (List<Uri>) -> Unit = { run(MediaRepo.trash(ctx, it, false)) }
    val doDelete: (List<Uri>) -> Unit = { run(MediaRepo.deleteForever(ctx, it)) }

    BackHandler(tab == 1 && album != null) { album = null }
    BackHandler(selected.isNotEmpty()) { selected = emptySet() }
    BackHandler(viewer != null) { viewer = null }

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
                            IconButton({ selected = source.map { it.id }.toSet() }) {
                                Icon(Icons.Default.SelectAll, "Select all")
                            }
                            if (!inTrash) IconButton({ share(ctx, urisOf(selected)) }) {
                                Icon(Icons.Default.Share, "Share")
                            }
                            if (inTrash) IconButton({ doRestore(urisOf(selected)) }) {
                                Icon(Icons.Default.Restore, "Restore")
                            } else IconButton({ doTrash(urisOf(selected)) }) {
                                Icon(Icons.Default.Delete, "Move to recycle bin")
                            }
                            IconButton({ doDelete(urisOf(selected)) }) {
                                Icon(Icons.Default.DeleteForever, "Delete permanently")
                            }
                        }
                    )
                } else {
                    TopAppBar(
                        title = {
                            Text(
                                when {
                                    inTrash -> "Recycle bin"
                                    tab == 1 -> album ?: "Albums"
                                    else -> "Photos"
                                }
                            )
                        },
                        navigationIcon = {
                            if (tab == 1 && album != null) IconButton({ album = null }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                            }
                        },
                        actions = {
                            if (inTrash && vm.trash.isNotEmpty()) {
                                IconButton({ doDelete(vm.trash.map { it.uri }) }) {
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
                        { Icon(Icons.Default.PhotoAlbum, null) }, label = { Text("Albums") })
                    NavigationBarItem(tab == 2, { tab = 2; selected = emptySet() },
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
                    showAlbumList -> AlbumGrid(vm.images) { album = it }
                    source.isEmpty() -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                        Text(if (vm.loading) "Loading…" else if (inTrash) "Recycle bin is empty" else "No photos found")
                    }
                    else -> PhotoGrid(
                        items = source,
                        selected = selected,
                        onOpen = { i ->
                            if (selected.isNotEmpty()) {
                                val id = source[i].id
                                selected = if (id in selected) selected - id else selected + id
                            } else viewer = i
                        },
                        onLong = { i ->
                            val id = source[i].id
                            selected = if (id in selected) selected - id else selected + id
                        }
                    )
                }
            }
        }

        val v = viewer
        if (v != null && source.isNotEmpty()) {
            Viewer(
                items = source,
                start = v,
                inTrash = inTrash,
                onClose = { viewer = null },
                onShare = { share(ctx, listOf(it.uri)) },
                onTrash = { doTrash(listOf(it.uri)) },
                onRestore = { doRestore(listOf(it.uri)) },
                onDelete = { doDelete(listOf(it.uri)) }
            )
        }
    }
}

/* ------------------------------------------------------------------ */
/* Grids                                                               */
/* ------------------------------------------------------------------ */

@Composable
fun PhotoGrid(
    items: List<Img>,
    selected: Set<Long>,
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
        itemsIndexed(items, key = { _, it -> it.id }) { i, img ->
            Thumb(img, img.id in selected, { onOpen(i) }, { onLong(i) })
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Thumb(img: Img, selected: Boolean, onClick: () -> Unit, onLong: () -> Unit) {
    val ctx = LocalContext.current
    val req = remember(img.uri) {
        ImageRequest.Builder(ctx).data(img.uri).size(320).crossfade(true).build()
    }
    Box(Modifier.aspectRatio(1f).combinedClickable(onClick = onClick, onLongClick = onLong)) {
        AsyncImage(
            model = req,
            contentDescription = img.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().then(
                if (selected) Modifier.padding(12.dp).clip(RoundedCornerShape(8.dp)) else Modifier
            )
        )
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
    val ctx = LocalContext.current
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
                val req = remember(list.first().uri) {
                    ImageRequest.Builder(ctx).data(list.first().uri).size(400).build()
                }
                AsyncImage(
                    model = req, contentDescription = name, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp))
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
/* Full-screen viewer                                                  */
/* ------------------------------------------------------------------ */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Viewer(
    items: List<Img>,
    start: Int,
    inTrash: Boolean,
    onClose: () -> Unit,
    onShare: (Img) -> Unit,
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
            key = { items[it].id },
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
                        "${cur.album} • ${pager.currentPage + 1}/${items.size} • ${cur.size / 1024} KB",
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
                // Only handle pinch, or pan while zoomed -> single-finger swipe still pages the pager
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

fun share(ctx: Context, uris: List<Uri>) {
    if (uris.isEmpty()) return
    val i = if (uris.size == 1)
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
    else
        Intent(Intent.ACTION_SEND_MULTIPLE)
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    i.type = "image/*"
    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(i, "Share"))
}
