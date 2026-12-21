package com.yingce.gallery.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yingce.gallery.data.Photo

/**
 * 作品网格。支持选择模式（长按进入），选中项显示高亮与勾选角标。
 *
 * 性能注意：单元格内容刻意保持轻量（无阴影、无动画），
 * 2000 项滚动时决定帧时间的是图片解码与列表复用，而不是这里的装饰。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GalleryGrid(
    photos: List<Photo>,
    selectionMode: Boolean,
    selectedIds: Set<Long>,
    onOpen: (Int) -> Unit,
    onToggleSelect: (Long) -> Unit,
    onLongPress: (Long) -> Unit,
    gridState: androidx.compose.foundation.lazy.grid.LazyGridState = rememberLazyGridState(),
    /** 顶部为悬浮玻璃栏预留的高度 */
    topInset: androidx.compose.ui.unit.Dp = 0.dp,
) {
    val context = LocalContext.current

    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        state = gridState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = topInset + 8.dp, bottom = 116.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        itemsIndexed(items = photos, key = { _, photo -> photo.id }) { index, photo ->
            val selected = photo.id in selectedIds
            val tileShape = RoundedCornerShape(14.dp)
            Column(
                modifier = Modifier.combinedClickable(
                    onClick = {
                        if (selectionMode) onToggleSelect(photo.id) else onOpen(index)
                    },
                    onLongClick = { onLongPress(photo.id) },
                ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(tileShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .then(
                            if (selected) {
                                Modifier.border(2.dp, MaterialTheme.colorScheme.primary, tileShape)
                            } else {
                                Modifier.border(0.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), tileShape)
                            },
                        ),
                ) {
                    if (com.yingce.gallery.data.MediaTypes.isVideoByName(photo.displayName)) {
                        VideoThumbnail(
                            model = PhotoSource.model(context, photo),
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        // TIFF / AVIF / JXL / EXR 走专门路径，其余交给 Coil（含缓存）
                        SmartThumbnail(
                            model = PhotoSource.model(context, photo),
                            displayName = photo.displayName,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    if (selected) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.24f)),
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(6.dp)
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                                .border(1.dp, Color.White.copy(alpha = 0.85f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("✓", color = Color.White, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                        }
                    }
                    if (photo.gpsLat != null) {
                        Text(
                            text = "GPS",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(5.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color.Black.copy(alpha = 0.55f))
                                .padding(horizontal = 5.dp, vertical = 2.dp),
                        )
                    }
                }
                // 界面只显示 display_name，绝不显示 stored_name 的 (1)(2) 后缀
                Text(
                    text = photo.displayName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp, start = 2.dp, end = 2.dp),
                )
            }
        }
    }
}
