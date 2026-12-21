package com.yingce.gallery.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateIntOffsetAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.yingce.gallery.data.Photo
import java.io.File

private val RAW_EXTS = setOf(
    "dng", "cr2", "cr3", "nef", "arw", "raf", "orf", "rw2", "pef", "srw",
    "x3f", "3fr", "mos", "mef", "dcr", "mrw", "erf", "sr2", "srf", "raw", "nrw",
)

internal fun isExrName(name: String): Boolean = name.substringAfterLast('.', "").lowercase() == "exr"

internal fun isJxlName(name: String): Boolean = name.substringAfterLast('.', "").lowercase() == "jxl"

internal fun isPlatformOnlyFormat(name: String): Boolean {
    val ext = name.substringAfterLast('.', "").lowercase()
    return ext == "jxl" || ext == "exr"
}

internal fun isTiffName(name: String): Boolean {
    val ext = name.substringAfterLast('.', "").lowercase()
    return ext == "tif" || ext == "tiff"
}

internal fun isRawName(name: String): Boolean {
    val ext = name.substringAfterLast('.', "").lowercase()
    return ext in RAW_EXTS
}

@Composable
fun ViewerScreen(
    photos: List<Photo>,
    startIndex: Int,
    onClose: () -> Unit,
    onDelete: (Photo) -> Unit,
) {
    val context = LocalContext.current
    val pagerState = rememberPagerState(initialPage = startIndex.coerceIn(0, photos.lastIndex)) {
        photos.size
    }

    var expanded by remember { mutableStateOf(false) }
    var videoFullscreen by remember { mutableStateOf(false) }
    var videoRotatedLandscape by remember { mutableStateOf(false) }
    var videoStatus by remember { mutableStateOf("") }
    var dragAccum by remember { mutableFloatStateOf(0f) }
    var pendingDelete by remember { mutableStateOf<Photo?>(null) }

    fun applyVideoOrientation(rotated: Boolean) {
        (context as? android.app.Activity)?.requestedOrientation = if (rotated) {
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else {
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    LaunchedEffect(pagerState.currentPage) {
        if (videoRotatedLandscape) {
            videoRotatedLandscape = false
            videoFullscreen = false
            applyVideoOrientation(false)
        }
    }

    val screenHeightDp = LocalConfiguration.current.screenHeightDp
    val panelHeight = (screenHeightDp * 0.62f).dp
    // 拖动条加高：露出更多可拖区域，减少误触退出
    val handleHeight = 104.dp
    val density = LocalDensity.current
    val hiddenPx = with(density) { (panelHeight - handleHeight).roundToPx() }
    val offset by animateIntOffsetAsState(
        targetValue = IntOffset(0, if (expanded) 0 else hiddenPx),
        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
        label = "infoSheet",
    )

    BackHandler(enabled = true) {
        when {
            pendingDelete != null -> pendingDelete = null
            expanded -> expanded = false
            videoRotatedLandscape -> {
                videoRotatedLandscape = false
                videoFullscreen = false
                applyVideoOrientation(false)
            }
            else -> onClose()
        }
    }

    DisposableEffect(Unit) {
        // 查看器打开期间挂起底层主网格的 GPU 毛玻璃录制，优先保证 HDR / 高分辨率 / RAW 解码与显示性能
        GlassPerformance.viewerOpen = true
        onDispose {
            GlassPerformance.viewerOpen = false
            (context as? android.app.Activity)?.let { a ->
                a.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                HdrDisplay.applyWindowHdrState(a, HdrDisplay.Kind.SDR)
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            val photo = photos[page]
            val isCurrent = (pagerState.currentPage == page)
            if (com.yingce.gallery.data.MediaTypes.isVideoByName(photo.displayName)) {
                VideoPlayerPage(
                    model = PhotoSource.model(context, photo),
                    isFullscreen = videoFullscreen,
                    onToggleFullscreen = { videoFullscreen = !videoFullscreen },
                    isRotatedLandscape = videoRotatedLandscape,
                    onToggleRotateClockwise = {
                        val next = !videoRotatedLandscape
                        videoRotatedLandscape = next
                        videoFullscreen = next
                        applyVideoOrientation(next)
                    },
                    onStatus = { if (isCurrent) videoStatus = it },
                    isCurrentPage = isCurrent,
                    controlBarBottomPadding = if (videoFullscreen) 0.dp else handleHeight,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                // 非视频：统一包一层缩放容器（双指放大 / 双击 100%）
                var intrinsicWidth by remember(photo.id) { mutableStateOf<Int?>(null) }
                Zoomable(intrinsicWidth = intrinsicWidth) {
                    if (isTiffName(photo.displayName)) {
                        TiffViewerPage(
                            photo = photo,
                            isCurrentPage = isCurrent,
                            onLoaded = { w, _ -> intrinsicWidth = w },
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else if (isRawName(photo.displayName)) {
                        // RAW 走原生解码（LibRaw），不交给 Coil
                        RawViewerPage(
                            photo = photo,
                            downsample = expanded,
                            onLoaded = { w, _ -> intrinsicWidth = w },
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else if (isExrName(photo.displayName)) {
                        ExrViewerPage(
                            photo = photo,
                            isCurrentPage = isCurrent,
                            onLoaded = { w, _ -> intrinsicWidth = w },
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else if (isJxlName(photo.displayName)) {
                        JxlViewerPage(
                            photo = photo,
                            isCurrentPage = isCurrent,
                            onLoaded = { w, _ -> intrinsicWidth = w },
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else if (isPlatformOnlyFormat(photo.displayName)) {
                        // 兜底
                        PlatformImageViewerPage(
                            photo = photo,
                            onLoaded = { w, _ -> intrinsicWidth = w },
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        // 普通图片走 HDR 感知解码：保留源色彩空间（P3/2020）与 Gainmap，仅当前页切换窗口模式
                        HdrImageViewerPage(
                            photo = photo,
                            isCurrentPage = isCurrent,
                            onLoaded = { w, _ -> intrinsicWidth = w },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }

        // HDR/色域状态（视频页显示，无离屏开销光学液态玻璃浮签）
        val currentIsVideo = com.yingce.gallery.data.MediaTypes.isVideoByName(photos[pagerState.currentPage].displayName)
        if (currentIsVideo && videoStatus.isNotBlank() && !videoFullscreen) {
            YingceGlass.ViewerGlassPill(
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(top = 66.dp, start = 12.dp, end = 96.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = videoStatus,
                    color = Color(0xFFD5DDE6),
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }

        // 顶部悬浮液态玻璃双胶囊（左：文件名；右：删除/关闭，零离屏模糊以保 HDR/RAW 性能）
        if (!videoFullscreen) Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            YingceGlass.ViewerGlassPill(
                shape = CircleShape,
                modifier = Modifier.weight(1f).height(42.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = photos[pagerState.currentPage].displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            YingceGlass.ViewerGlassPill(
                shape = CircleShape,
                modifier = Modifier.height(42.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = { pendingDelete = photos[pagerState.currentPage] },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    ) {
                        Text("删除", color = Color(0xFFFFB4AB), style = MaterialTheme.typography.labelLarge)
                    }
                    TextButton(
                        onClick = onClose,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    ) {
                        Text("关闭", color = Color.White, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }

        // 底部可上滑展开的信息面板（RAW 预览时保持纯不透明底减少 GPU 混合开销）
        val current = photos[pagerState.currentPage]
        val currentIsRaw = isRawName(current.displayName)
        val sheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        if (!videoFullscreen) Surface(
            shape = sheetShape,
            color = if (currentIsRaw) {
                MaterialTheme.colorScheme.surface
            } else {
                MaterialTheme.colorScheme.surface.copy(alpha = 0.90f)
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(panelHeight)
                .offset { offset }
                .border(
                    width = 1.dp,
                    brush = Brush.linearGradient(
                        listOf(
                            Color.White.copy(alpha = 0.34f),
                            Color.White.copy(alpha = 0.08f),
                            Color.White.copy(alpha = 0.16f),
                        ),
                    ),
                    shape = sheetShape,
                ),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // 拖拽把手：上滑展开 / 下滑收起
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(handleHeight)
                        .pointerInput(expanded) {
                            detectVerticalDragGestures(
                                onDragStart = { dragAccum = 0f },
                                onDragEnd = {
                                    if (dragAccum < -60f) expanded = true
                                    else if (dragAccum > 60f) expanded = false
                                    dragAccum = 0f
                                },
                                onVerticalDrag = { _, delta -> dragAccum += delta },
                            )
                        }
                        .padding(horizontal = 20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier
                                .width(42.dp)
                                .height(4.dp)
                                .background(
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                    RoundedCornerShape(2.dp),
                                ),
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = if (expanded) "下滑收起" else "上滑查看信息",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                DetailContent(
                    photo = current,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    pendingDelete?.let { photo ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("从影·册中删除？") },
            text = {
                Text(
                    "只会删除 App 内的副本与记录，不会删除手机里的原文件。\n\n" +
                        "文件：${photo.displayName}"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    onDelete(photo)
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            },
        )
    }
}
