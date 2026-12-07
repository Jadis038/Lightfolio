package com.yingce.gallery.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.yingce.gallery.data.DeviceImage
import com.yingce.gallery.data.GalleryAccess
import com.yingce.gallery.data.ImportItem
import com.yingce.gallery.data.MediaStoreSource
import com.yingce.gallery.data.SourceKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 应用内相册选择器（MediaStore 来源）。
 *
 * V1.56 起**按相册（bucket）浏览**，与系统相册一致：
 *  - 第一级：相册列表（封面 + 名称 + 张数），外加「全部照片」入口
 *  - 第二级：进入某个相册后按网格多选
 *  - 选择结果跨相册累积，不会被"只分照片/视频"的筛选挡住
 *
 * Android 14+ 用户可能只授予"部分照片"（READ_MEDIA_VISUAL_USER_SELECTED），
 * 此时顶部出现"申请访问全部"入口。
 */
@Composable
fun MediaPickerScreen(
    onClose: () -> Unit,
    onConfirm: (List<ImportItem>) -> Unit,
) {
    val context = LocalContext.current
    var fullAccess by remember { mutableStateOf(GalleryAccess.hasFullAccess(context)) }
    var partialAccess by remember { mutableStateOf(GalleryAccess.hasPartialAccess(context)) }
    var images by remember { mutableStateOf<List<DeviceImage>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<Long>>(emptySet()) }
    // null = 相册列表；"__ALL__" = 全部照片；其它 = 相册名
    var openedAlbum by remember { mutableStateOf<String?>(null) }

    val albums = remember(images) {
        images.groupBy { it.bucketName.ifBlank { "其它" } }
            .map { (name, list) -> name to list.sortedByDescending { it.dateModifiedMs } }
            .sortedByDescending { it.second.size }
    }

    val shownInAlbum: List<DeviceImage> = remember(images, openedAlbum) {
        when (val key = openedAlbum) {
            null -> emptyList()
            "__ALL__" -> images
            else -> images.filter { it.bucketName.ifBlank { "其它" } == key }
                .sortedByDescending { it.dateModifiedMs }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        fullAccess = GalleryAccess.hasFullAccess(context)
        partialAccess = GalleryAccess.hasPartialAccess(context)
    }

    val requestAllLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        fullAccess = GalleryAccess.hasFullAccess(context)
        partialAccess = GalleryAccess.hasPartialAccess(context)
    }

    LaunchedEffect(fullAccess, partialAccess) {
        if (GalleryAccess.hasAnyAccess(context)) {
            loading = true
            val imgs = withContext(Dispatchers.IO) { MediaStoreSource.queryImages(context) }
            val vids = withContext(Dispatchers.IO) { MediaStoreSource.queryVideos(context) }
            images = (imgs + vids).sortedByDescending { it.dateModifiedMs }
            loading = false
        }
    }

    androidx.activity.compose.BackHandler(enabled = true) {
        if (openedAlbum != null) openedAlbum = null else onClose()
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 顶部栏
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (openedAlbum != null) {
                    TextButton(onClick = { openedAlbum = null }) { Text("← 相册") }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when (val key = openedAlbum) {
                            null -> "从相册选择"
                            "__ALL__" -> "全部照片"
                            else -> key
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = when {
                            !GalleryAccess.hasAnyAccess(context) -> "尚未授权"
                            partialAccess -> "仅能访问部分照片"
                            openedAlbum == null -> "${albums.size} 个相册 · 已选 ${selected.size}"
                            else -> "${shownInAlbum.size} 张 · 已选 ${selected.size}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onClose) { Text("关闭") }
            }

            // 部分授权提示
            if (partialAccess && !fullAccess) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "系统只允许访问你选中的部分照片，可选择「申请访问全部」以浏览整个相册。",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = {
                            requestAllLauncher.launch(Manifest.permission.READ_MEDIA_IMAGES)
                        }) { Text("申请访问全部") }
                    }
                }
            }

            when {
                !GalleryAccess.hasAnyAccess(context) -> {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text("需要读取相册的权限才能浏览并导入照片", style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = {
                            permissionLauncher.launch(GalleryAccess.requiredPermissions())
                        }) { Text("授权读取相册") }
                    }
                }

                loading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("正在读取相册…", style = MaterialTheme.typography.bodyMedium)
                    }
                }

                images.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("相册里没有可导入的图片", style = MaterialTheme.typography.bodyMedium)
                    }
                }

                // ---------- 第一级：相册列表 ----------
                openedAlbum == null -> {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        item {
                            AlbumCard(
                                title = "全部照片",
                                count = images.size,
                                coverUri = images.firstOrNull()?.uri,
                                isAll = true,
                                onClick = { openedAlbum = "__ALL__" },
                            )
                        }
                        items(albums, key = { it.first }) { (name, list) ->
                            AlbumCard(
                                title = name,
                                count = list.size,
                                coverUri = list.firstOrNull()?.uri,
                                isAll = false,
                                onClick = { openedAlbum = name },
                            )
                        }
                    }
                    BottomBar(
                        total = images.size,
                        selectedCount = selected.size,
                        onImport = {
                            val items = images.filter { it.id in selected }.map { it.toImportItem() }
                            onConfirm(items)
                        },
                    )
                }

                // ---------- 第二级：相册内多选 ----------
                else -> {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(4),
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(shownInAlbum, key = { it.id }) { image ->
                            MediaCell(
                                image = image,
                                selected = image.id in selected,
                                onClick = {
                                    selected = if (image.id in selected) {
                                        selected - image.id
                                    } else {
                                        selected + image.id
                                    }
                                },
                            )
                        }
                    }
                    BottomBar(
                        total = shownInAlbum.size,
                        selectedCount = selected.size,
                        onImport = {
                            val items = images.filter { it.id in selected }.map { it.toImportItem() }
                            onConfirm(items)
                        },
                    )
                }
            }
        }
    }
}

private fun DeviceImage.toImportItem(): ImportItem {
    // 图片：DATE_TAKEN（拍摄）优先；视频没有 EXIF，按"创建媒体日期" DATE_ADDED 优先
    val isVideo = com.yingce.gallery.data.MediaTypes.isVideoByName(displayName)
    val time = if (isVideo) {
        dateAddedMs.takeIf { it > 0 } ?: dateModifiedMs.takeIf { it > 0 } ?: dateTakenMs
    } else {
        dateTakenMs.takeIf { it > 0 } ?: dateModifiedMs
    }
    return ImportItem(
        uri = uri,
        displayName = displayName,
        sizeBytes = sizeBytes,
        mimeType = mimeType,
        fileTime = time,
        sourceKind = SourceKind.MEDIASTORE,
    )
}

@Composable
private fun AlbumCard(
    title: String,
    count: Int,
    coverUri: android.net.Uri?,
    isAll: Boolean,
    onClick: () -> Unit,
) {
    Column(modifier = Modifier.clickable(onClick = onClick)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            if (coverUri != null) {
                AsyncImage(
                    model = coverUri,
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (isAll) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.35f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("全部", color = Color.White, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            "$count 张",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun MediaCell(image: DeviceImage, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick),
    ) {
        if (com.yingce.gallery.data.MediaTypes.isVideoByName(image.displayName)) {
            VideoThumbnail(model = image.uri, modifier = Modifier.fillMaxSize())
        } else {
            AsyncImage(
                model = image.uri,
                contentDescription = image.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (selected) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.3f))
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(3.dp)
                    .size(18.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) { Text("✓", color = Color.White, style = MaterialTheme.typography.labelSmall) }
        }
        Text(
            text = image.displayName,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.35f))
                .padding(horizontal = 3.dp, vertical = 1.dp),
        )
    }
}

@Composable
private fun BottomBar(total: Int, selectedCount: Int, onImport: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "共 $total 张",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Button(enabled = selectedCount > 0, onClick = onImport) {
            Text(if (selectedCount == 0) "导入" else "导入 $selectedCount 张")
        }
    }
}
