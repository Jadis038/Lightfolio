package com.yingce.gallery.ui

import android.content.Context
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yingce.gallery.data.Photo

/** 液态玻璃紧凑胶囊按钮（顶栏筛选/导入用），支持按压缩放与镜面描边。 */
@Composable
fun GlassIconButton(
    label: String,
    useBackdrop: Boolean = true,
    backdrop: LiquidGlassBackdropState? = null,
    onClick: () -> Unit,
) {
    val active = label.contains("•")
    val isDark = isSystemInDarkTheme()
    val fg = when {
        active -> if (isDark) Color(0xFF9DF2C6) else Color(0xFF0A5430)
        else -> MaterialTheme.colorScheme.onSurface
    }
    YingceGlass.LiquidGlassButton(
        onClick = onClick,
        modifier = Modifier.height(38.dp),
        shape = CircleShape,
        backdrop = if (useBackdrop) backdrop else null,
        blurRadius = 16.dp,
        elevation = if (useBackdrop) 6.dp else 0.dp,
        accentTint = if (active) MaterialTheme.colorScheme.primary else null,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
            color = fg,
            modifier = Modifier.padding(horizontal = 14.dp),
        )
    }
}

/**
 * Apple Liquid Glass 悬浮底部双标签停靠栏：
 *  - 真实 GPU 磨砂折射背景 + Fresnel 镜面亮边
 *  - 内部液态翡翠高光指示胶囊随切换弹簧滑动
 */
@Composable
fun LiquidGlassTabDock(
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    backdrop: LiquidGlassBackdropState? = null,
    modifier: Modifier = Modifier,
) {
    val isDark = isSystemInDarkTheme()
    val pillWidth = 108.dp
    val pillGap = 4.dp
    val indicatorOffset by animateDpAsState(
        targetValue = if (selectedTab == 0) 0.dp else pillWidth + pillGap,
        animationSpec = YingceMotion.expressive(),
        label = "dockSlide",
    )

    YingceGlass.LiquidGlassSurface(
        modifier = modifier.height(54.dp),
        shape = CircleShape,
        backdrop = backdrop,
        blurRadius = 10.dp,
        elevation = 16.dp,
    ) {
        Box(modifier = Modifier.padding(4.dp)) {
            // 滑动的液态高亮选中胶囊
            Box(
                modifier = Modifier
                    .offset(x = indicatorOffset)
                    .width(pillWidth)
                    .height(46.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.verticalGradient(
                            0f to MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.92f else 0.95f),
                            1f to YingceColors.AccentDark.copy(alpha = if (isDark) 0.88f else 0.98f),
                        ),
                    )
                    .border(
                        width = 0.9.dp,
                        brush = Brush.linearGradient(
                            listOf(
                                Color.White.copy(alpha = if (isDark) 0.58f else 0.78f),
                                Color.White.copy(alpha = 0.14f),
                                Color.White.copy(alpha = 0.30f),
                            ),
                        ),
                        shape = CircleShape,
                    ),
            )

            Row(horizontalArrangement = Arrangement.spacedBy(pillGap)) {
                DockTabLabel(
                    text = "总相册",
                    selected = selectedTab == 0,
                    width = pillWidth,
                    onClick = { onSelectTab(0) },
                )
                DockTabLabel(
                    text = "相册",
                    selected = selectedTab == 1,
                    width = pillWidth,
                    onClick = { onSelectTab(1) },
                )
            }
        }
    }
}

@Composable
private fun DockTabLabel(
    text: String,
    selected: Boolean,
    width: Dp,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .width(width)
            .height(46.dp)
            .clip(CircleShape)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f),
        )
    }
}

/** 独立圆形液态玻璃悬浮动作按钮（模仿 iOS 26 底部停靠栏旁的悬浮圆钮）。 */
@Composable
fun LiquidGlassFab(
    symbol: String,
    contentDescription: String,
    backdrop: LiquidGlassBackdropState? = null,
    accent: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    YingceGlass.LiquidGlassButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.size(54.dp),
        shape = CircleShape,
        backdrop = backdrop,
        blurRadius = 10.dp,
        elevation = 16.dp,
        accentTint = if (accent) MaterialTheme.colorScheme.primary else null,
    ) {
        Text(
            text = symbol,
            fontSize = 24.sp,
            fontWeight = FontWeight.Normal,
            color = if (accent) Color.White else MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** 兼容保留的 TabPill。 */
@Composable
fun TabPill(text: String, selected: Boolean, onClick: () -> Unit) {
    val bg = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent
    val fg = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = Modifier
            .width(108.dp)
            .height(42.dp)
            .clip(CircleShape)
            .background(bg)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = fg,
        )
    }
}

/**
 * 相册页：展示"全部作品"入口 + 用户新建的相册卡片（液态微透边框卡片，封面缩略图与实时张数）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AlbumsScreen(
    photos: android.graphics.Bitmap? = null,
    albumNames: List<String>,
    totalCount: Int,
    onNewAlbum: () -> Unit,
    onOpenAll: () -> Unit,
    onOpenAlbum: (String) -> Unit = {},
    /** 长按相册（用于删除） */
    onLongPressAlbum: (String) -> Unit = {},
    topInset: Dp = 0.dp,
    allPhotos: List<Photo> = emptyList(),
) {
    val context = LocalContext.current
    val photoById = remember(allPhotos) { allPhotos.associateBy { it.id } }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = topInset + 10.dp,
            bottom = 120.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        item {
            AlbumCard(
                title = "全部作品",
                subtitle = if (totalCount == 0) "暂无作品" else "$totalCount 张",
                coverPhoto = allPhotos.firstOrNull(),
                isHidden = false,
                accentBadge = true,
                onClick = onOpenAll,
                onLongClick = {},
            )
        }

        if (albumNames.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 56.dp, bottom = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("还没有自定义相册", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "点击右下角「+」新建相册分类管理作品",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else {
            item {
                Text(
                    text = "我的相册 · ${albumNames.size}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 6.dp, top = 12.dp, bottom = 2.dp),
                )
            }
            items(albumNames, key = { it }) { name ->
                val memberIds = AlbumMembers.members(context, name)
                val memberPhotos = memberIds.mapNotNull { photoById[it] }
                val count = memberPhotos.size
                val visible = AlbumMembers.isVisible(context, name)
                AlbumCard(
                    title = name,
                    subtitle = if (count == 0) "空相册" else "$count 张",
                    coverPhoto = memberPhotos.firstOrNull(),
                    isHidden = !visible,
                    accentBadge = false,
                    onClick = { onOpenAlbum(name) },
                    onLongClick = { onLongPressAlbum(name) },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AlbumCard(
    title: String,
    subtitle: String,
    coverPhoto: Photo?,
    isHidden: Boolean,
    accentBadge: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val context = LocalContext.current
    val isDark = isSystemInDarkTheme()
    val shape = RoundedCornerShape(22.dp)
    val rim = remember(isDark, accentBadge) {
        Brush.linearGradient(
            listOf(
                if (accentBadge) YingceColors.Accent.copy(alpha = 0.55f)
                else Color.White.copy(alpha = if (isDark) 0.22f else 0.85f),
                Color.White.copy(alpha = if (isDark) 0.05f else 0.25f),
                Color.White.copy(alpha = if (isDark) 0.14f else 0.65f),
            ),
        )
    }
    val cardBg = remember(isDark) {
        if (isDark) {
            Brush.verticalGradient(
                listOf(Color(0xFF1A1E28).copy(alpha = 0.90f), Color(0xFF12151C).copy(alpha = 0.94f)),
            )
        } else {
            Brush.verticalGradient(
                listOf(Color.White.copy(alpha = 0.94f), Color(0xFFF6F8FC).copy(alpha = 0.94f)),
            )
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(cardBg)
            .border(0.9.dp, rim, shape)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(62.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(
                    if (accentBadge) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceVariant,
                )
                .border(
                    0.6.dp,
                    Color.White.copy(alpha = if (isDark) 0.14f else 0.6f),
                    RoundedCornerShape(14.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (coverPhoto != null && !com.yingce.gallery.data.MediaTypes.isVideoByName(coverPhoto.displayName)) {
                SmartThumbnail(
                    model = PhotoSource.model(context, coverPhoto),
                    displayName = coverPhoto.displayName,
                    modifier = Modifier.fillMaxSize(),
                )
            } else if (coverPhoto != null) {
                VideoThumbnail(
                    model = PhotoSource.model(context, coverPhoto),
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(
                    text = title.take(1).ifBlank { "册" },
                    style = MaterialTheme.typography.titleLarge,
                    color = if (accentBadge) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isHidden) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "已隐藏",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f))
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
            }
            Spacer(Modifier.height(3.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Text(
            text = "›",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
            modifier = Modifier.padding(horizontal = 8.dp),
        )
    }
}

/** 相册名持久化（SharedPreferences，简单可靠，不引入新表）。 */
object AlbumStore {
    private const val PREF = "yingce_albums"
    private const val KEY = "names"

    fun load(context: Context): List<String> =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString(KEY, "")
            ?.split('\n')
            ?.filter { it.isNotBlank() }
            ?: emptyList()

    fun remove(context: Context, name: String): List<String> {
        val current = load(context).toMutableList()
        current.removeAll { it == name }
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString(KEY, current.joinToString("\n"))
            .apply()
        return current
    }

    fun add(context: Context, name: String): List<String> {
        val current = load(context).toMutableList()
        if (name.isNotBlank() && name !in current) current.add(name.trim())
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString(KEY, current.joinToString("\n"))
            .apply()
        return current
    }
}

/** 新建相册的输入弹窗。 */
@Composable
fun NewAlbumDialog(onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("新建相册") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("相册名称") },
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(
                onClick = { if (name.isNotBlank()) onConfirm(name) },
                enabled = name.isNotBlank(),
            ) { Text("创建") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

/** 液态玻璃文字胶囊按钮。 */
@Composable
fun TextPillButton(
    label: String,
    useBackdrop: Boolean = true,
    backdrop: LiquidGlassBackdropState? = null,
    onClick: () -> Unit,
) {
    YingceGlass.LiquidGlassButton(
        onClick = onClick,
        modifier = Modifier.height(36.dp),
        shape = CircleShape,
        backdrop = if (useBackdrop) backdrop else null,
        blurRadius = 16.dp,
        elevation = if (useBackdrop) 6.dp else 0.dp,
        accentTint = MaterialTheme.colorScheme.primary,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.padding(horizontal = 14.dp),
        )
    }
}
