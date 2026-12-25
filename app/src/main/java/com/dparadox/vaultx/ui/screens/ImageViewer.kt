@file:OptIn(ExperimentalFoundationApi::class)

package com.dparadox.vaultx.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.navigation.NavController
import coil.compose.AsyncImage
import com.dparadox.vaultx.VaultXApp
import com.dparadox.vaultx.data.db.Favorite
import com.dparadox.vaultx.data.files.FileKind
import com.dparadox.vaultx.data.files.FileOps
import com.dparadox.vaultx.ui.ViewerQueue
import com.dparadox.vaultx.ui.externalOpen
import com.dparadox.vaultx.work.FileOpProgress
import com.dparadox.vaultx.work.Uploads
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Gallery-style viewer: swipe through the images of the folder, pinch / double-tap to zoom.
 * Tap an empty spot to hide or show the bars. Bottom bar: Share, Rotate, Delete, Info, More.
 */
@Composable
fun ImageScreen(path: String, nav: NavController) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val sl = remember { (ctx.applicationContext as VaultXApp).sl }
    val scope = rememberCoroutineScope()
    val files = remember(path) { mutableStateListOf<File>().also { it.addAll(ViewerQueue.listFor(path) ?: FileOps.siblings(File(path), FileKind.IMAGE)) } }
    val start = files.indexOfFirst { it.path == path }.coerceAtLeast(0)
    val pager = rememberPagerState(initialPage = start) { files.size }
    val rotations = remember { mutableStateMapOf<String, Int>() }
    var bars by remember { mutableStateOf(true) }
    var zoomed by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<File?>(null) }
    var confirmDelete by remember { mutableStateOf<File?>(null) }
    var more by remember { mutableStateOf(false) }

    val current: File? = files.getOrNull(pager.currentPage)

    LaunchedEffect(files.size) { if (files.isEmpty()) nav.popBackStack() }
    LaunchedEffect(bars) {
        val w = ctx.findActivity()?.window ?: return@LaunchedEffect
        val c = WindowCompat.getInsetsController(w, view)
        if (bars) c.show(WindowInsetsCompat.Type.systemBars()) else c.hide(WindowInsetsCompat.Type.systemBars())
    }
    DisposableEffect(Unit) {
        onDispose { ctx.findActivity()?.let { WindowCompat.getInsetsController(it.window, view).show(WindowInsetsCompat.Type.systemBars()) } }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = !zoomed, key = { files.getOrNull(it)?.path ?: it }) { i ->
            val f = files.getOrNull(i)
            if (f != null) {
                ZoomableImage(f, rotations[f.path] ?: 0, onTap = { bars = !bars }, onZoom = { z -> if (pager.currentPage == i) zoomed = z })
            }
        }

        AnimatedVisibility(bars, Modifier.align(Alignment.TopStart), enter = fadeIn(), exit = fadeOut()) {
            Row(
                Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.7f), Color.Transparent)))
                    .statusBarsPadding().padding(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton({ nav.popBackStack() }) { Icon(Icons.Rounded.ArrowBack, "Back", tint = Color.White) }
                Column(Modifier.weight(1f)) {
                    Text("${minOf(pager.currentPage + 1, files.size)} of ${files.size}", color = Color.White, style = MaterialTheme.typography.titleSmall)
                    Text(current?.name.orEmpty(), color = Color.White.copy(alpha = 0.75f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        AnimatedVisibility(bars, Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
            Row(
                Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.75f))))
                    .navigationBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                BarButton(Icons.Rounded.Share, "Share") {
                    current?.let { f ->
                        runCatching {
                            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
                            val send = Intent(Intent.ACTION_SEND).setType(FileOps.mime(f)).putExtra(Intent.EXTRA_STREAM, uri)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            ctx.startActivity(Intent.createChooser(send, "Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }.onFailure { Toast.makeText(ctx, it.message ?: "Cannot share", Toast.LENGTH_SHORT).show() }
                    }
                }
                BarButton(Icons.Rounded.Rotate90DegreesCw, "Rotate") {
                    current?.let { f -> rotations[f.path] = (rotations[f.path] ?: 0) + 90 }
                }
                BarButton(Icons.Rounded.Delete, "Delete") { confirmDelete = current }
                BarButton(Icons.Rounded.Info, "Info") { info = current }
                Box {
                    BarButton(Icons.Rounded.MoreVert, "More") { more = true }
                    DropdownMenu(more, { more = false }) {
                        DropdownMenuItem(text = { Text("Open with…") }, leadingIcon = { Icon(Icons.Rounded.OpenInNew, null) },
                            onClick = { more = false; current?.let { externalOpen(ctx, it) } })
                        DropdownMenuItem(text = { Text("Upload to Telegram") }, leadingIcon = { Icon(Icons.Rounded.CloudUpload, null) },
                            onClick = {
                                more = false
                                current?.let { f ->
                                    scope.launch { Uploads.enqueue(ctx, sl, listOf(f)); Toast.makeText(ctx, "Queued for Telegram", Toast.LENGTH_SHORT).show() }
                                }
                            })
                        DropdownMenuItem(text = { Text("Favorite / unfavorite") }, leadingIcon = { Icon(Icons.Rounded.Star, null) },
                            onClick = {
                                more = false
                                current?.let { f ->
                                    scope.launch(Dispatchers.IO) {
                                        val dao = sl.db.favDao()
                                        if (dao.isFav(f.path) > 0) dao.removeFav(f.path) else dao.addFav(Favorite(f.path, System.currentTimeMillis()))
                                    }
                                }
                            })
                        DropdownMenuItem(text = { Text("Copy path") }, leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) },
                            onClick = {
                                more = false
                                current?.let {
                                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("path", it.path))
                                    Toast.makeText(ctx, "Path copied", Toast.LENGTH_SHORT).show()
                                }
                            })
                    }
                }
            }
        }
    }

    confirmDelete?.let { f ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Move to recycle bin?") }, text = { Text(f.name) },
            confirmButton = {
                TextButton({
                    confirmDelete = null
                    scope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) {
                                FileOpProgress.run(ctx, "Moving to recycle bin", "Moved ${f.name} to recycle bin") { reporter ->
                                    kotlinx.coroutines.runBlocking { sl.trash.trash(f, reporter) }
                                }
                            }
                        }
                            .onSuccess { files.remove(f) }
                            .onFailure { Toast.makeText(ctx, it.message ?: "Delete failed", Toast.LENGTH_SHORT).show() }
                    }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton({ confirmDelete = null }) { Text("Cancel") } }
        )
    }
    info?.let { f -> ImageInfoDialog(f) { info = null } }
}

@Composable
private fun BarButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier.defaultMinSize(minWidth = 56.dp).pointerInput(Unit) { detectTapGestures { onClick() } }.padding(vertical = 4.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, label, tint = Color.White)
        Text(label, color = Color.White, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun ImageInfoDialog(f: File, onDismiss: () -> Unit) {
    val dims by produceState("…", f.path) {
        value = withContext(Dispatchers.IO) {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, o)
            if (o.outWidth > 0) "${o.outWidth} × ${o.outHeight}" else "unknown"
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(f.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Path: ${f.parent}")
                Text("Size: ${FileOps.formatSize(f.length())}")
                Text("Resolution: $dims")
                Text("Modified: ${SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault()).format(Date(f.lastModified()))}")
                Text("Type: ${FileOps.mime(f)}")
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Close") } }
    )
}

@Composable
private fun ZoomableImage(f: File, rotation: Int, onTap: () -> Unit, onZoom: (Boolean) -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(Size.Zero) }
    var intrinsic by remember { mutableStateOf(Size.Zero) }
    val angle by animateFloatAsState(rotation.toFloat(), label = "rotate")
    LaunchedEffect(scale) { onZoom(scale > 1.01f) }
    LaunchedEffect(rotation) { scale = 1f; offset = Offset.Zero }

    // A quarter turn swaps width and height of the picture, so shrink it until the turned picture fits the screen.
    val sideways = (rotation / 90) % 2 != 0
    val fit = if (sideways && box.width > 0f && box.height > 0f && intrinsic.width > 0f && intrinsic.height > 0f) {
        val r = minOf(box.width / intrinsic.width, box.height / intrinsic.height)
        val dw = intrinsic.width * r
        val dh = intrinsic.height * r
        minOf(box.width / dh, box.height / dw)
    } else 1f
    val fitAnimated by animateFloatAsState(fit, label = "fit")

    /**
     * Clamp pan so the picture never leaves a gap at an edge, and stays
     * centred while it is smaller than the viewport. Uses the real displayed
     * size (ContentScale.Fit letterbox + rotation bounds), not the full box:
     * the old box*(scale-1)/2 limit let letterboxed images slide into a corner.
     */
    fun clampOffset(o: Offset, s: Float): Offset {
        if (s <= 1f || box.width <= 0f || box.height <= 0f) return Offset.Zero
        val base = if (intrinsic.width > 0f && intrinsic.height > 0f) {
            val r = minOf(box.width / intrinsic.width, box.height / intrinsic.height)
            Size(intrinsic.width * r, intrinsic.height * r)
        } else box
        val w = base.width * s * fitAnimated
        val h = base.height * s * fitAnimated
        val rad = Math.toRadians(angle.toDouble())
        val cos = kotlin.math.abs(kotlin.math.cos(rad)).toFloat()
        val sin = kotlin.math.abs(kotlin.math.sin(rad)).toFloat()
        val visualW = w * cos + h * sin
        val visualH = w * sin + h * cos
        val mx = maxOf(0f, (visualW - box.width) / 2f)
        val my = maxOf(0f, (visualH - box.height) / 2f)
        return Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
    }

    /**
     * Zoom around a focal point. graphicsLayer scales around the box centre
     * and then translates by [offset], so a content point q lands at
     * centre + offset + scale*(q-centre). Keeping the point under
     * [prevFocal] under [focal] after scaling by r = new/old gives:
     *   offset' = focal - centre - r*(prevFocal - centre - offset)
     * (one-finger pan is the r=1 case: offset' = offset + pan).
     */
    fun zoomAround(newScale: Float, focal: Offset, prevFocal: Offset = focal) {
        val old = scale
        val new = newScale.coerceIn(1f, 6f)
        if (box.width <= 0f) { scale = new; offset = Offset.Zero; return }
        val centre = Offset(box.width / 2f, box.height / 2f)
        val r = if (old > 0f) new / old else 1f
        val raw = focal - centre - (prevFocal - centre - offset) * r
        scale = new
        offset = clampOffset(raw, new)
    }

    AsyncImage(
        model = f, contentDescription = null, contentScale = ContentScale.Fit,
        onSuccess = { s -> intrinsic = s.painter.intrinsicSize },
        modifier = Modifier.fillMaxSize()
            .onSizeChanged { box = Size(it.width.toFloat(), it.height.toFloat()) }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = { pos ->
                        if (scale > 1.01f) { scale = 1f; offset = Offset.Zero }
                        else zoomAround(2.5f, pos)
                    }
                )
            }
            .pointerInput(Unit) {
                // Pinch always zooms; one-finger pan only while zoomed in (otherwise the pager gets the swipe).
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val ev = awaitPointerEvent()
                        val zoom = ev.calculateZoom(); val pan = ev.calculatePan()
                        if (ev.changes.size > 1 || scale > 1f) {
                            // Zoom around the pinch centroid (not the centre /
                            // corner): the point under the fingers stays there.
                            val centroid = ev.calculateCentroid()
                            if (centroid.isSpecified) {
                                zoomAround(scale * zoom, centroid, centroid - pan)
                            } else {
                                zoomAround(scale * zoom, Offset(size.width / 2f, size.height / 2f))
                            }
                            ev.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (ev.changes.any { it.pressed })
                }
            }
            .graphicsLayer(
                scaleX = scale * fitAnimated, scaleY = scale * fitAnimated,
                translationX = offset.x, translationY = offset.y, rotationZ = angle
            )
    )
}
