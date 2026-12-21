package com.yingce.gallery.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yingce.gallery.data.Photo
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/** 相册内容页：空态给导入入口，底部左分享（含无压缩 ZIP 分享微信并自动删除）、右显示开关。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AlbumDetailScreen(
    albumName: String,
    photos: List<Photo>,
    visibleInMain: Boolean,
    onBack: () -> Unit,
    onImportGallery: () -> Unit,
    onImportFile: () -> Unit,
    onImportFromAll: () -> Unit,
    onImportFolder: () -> Unit = {},
    onToggleVisible: () -> Unit,
    onOpenPhoto: (Int) -> Unit = {},
    onFilter: () -> Unit = {},
    onDeletePhotos: (List<Photo>) -> Unit = {},
) {
    val context = LocalContext.current
    var topImportMenu by remember { mutableStateOf(false) }
    var centerImportMenu by remember { mutableStateOf(false) }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }

    var sharing by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var zipping by remember { mutableStateOf(false) }
    var zipProgress by remember { mutableStateOf("") }
    var shareStatus by remember { mutableStateOf<String?>(null) }
    var shareMenu by remember { mutableStateOf(false) }
    var pendingDeleteZip by remember { mutableStateOf<File?>(null) }

    val zipShareLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        // 分享一次返回后立即删除临时 ZIP，不再保留
        pendingDeleteZip?.let { runCatching { it.delete() } }
        pendingDeleteZip = null
        AlbumShare.cleanupShareZips(context)
        shareStatus = "分享完成，临时压缩包已自动删除"
    }

    val scope = rememberCoroutineScope()

    LaunchedEffect(shareStatus) {
        if (shareStatus != null) {
            delay(3200)
            shareStatus = null
        }
    }

    LaunchedEffect(photos.map { it.id }) {
        if (selectedIds.isNotEmpty()) {
            val alive = selectedIds.filter { id -> photos.any { it.id == id } }.toSet()
            if (alive.isEmpty()) {
                selectionMode = false
                selectedIds = emptySet()
            } else if (alive.size != selectedIds.size) {
                selectedIds = alive
            }
        }
    }

    BackHandler(enabled = true) {
        if (selectionMode) {
            selectionMode = false
            selectedIds = emptySet()
        } else {
            onBack()
        }
    }

    val albumBackdrop = rememberLiquidGlassBackdropState()
    albumBackdrop.localEnabled = photos.isNotEmpty()

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // 照片网格全屏铺开（携带不透明底色，确保 GPU 模糊背景层 100% 实底）
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .liquidGlassSource(albumBackdrop)
                    .background(MaterialTheme.colorScheme.background),
            ) {
                if (photos.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("相册里还没有图片", style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "可从系统相册、文件或总相册导入",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(18.dp))
                            Box {
                                YingceGlass.LiquidGlassButton(
                                    onClick = { centerImportMenu = true },
                                    modifier = Modifier.width(168.dp).height(48.dp),
                                    shape = CircleShape,
                                    accentTint = MaterialTheme.colorScheme.primary,
                                    elevation = 12.dp,
                                ) {
                                    Text(
                                        "导入图片",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                                DropdownMenu(expanded = centerImportMenu, onDismissRequest = { centerImportMenu = false }) {
                                    DropdownMenuItem(text = { Text("从相册导入（MediaStore）") }, onClick = { centerImportMenu = false; onImportGallery() })
                                    DropdownMenuItem(text = { Text("从文件管理导入（SAF）") }, onClick = { centerImportMenu = false; onImportFile() })
                                    DropdownMenuItem(text = { Text("从总相册导入") }, onClick = { centerImportMenu = false; onImportFromAll() })
                                    DropdownMenuItem(text = { Text("从文件夹导入（整个目录）") }, onClick = { centerImportMenu = false; onImportFolder() })
                                }
                            }
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 88.dp, bottom = 112.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(photos, key = { _, p -> p.id }) { index, p ->
                            val selected = p.id in selectedIds
                            val tileShape = RoundedCornerShape(14.dp)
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
                                    )
                                    .combinedClickable(
                                        onClick = {
                                            if (selectionMode) {
                                                selectedIds = if (selected) selectedIds - p.id else selectedIds + p.id
                                            } else {
                                                onOpenPhoto(index)
                                            }
                                        },
                                        onLongClick = {
                                            selectionMode = true
                                            selectedIds = selectedIds + p.id
                                        },
                                    ),
                            ) {
                                SmartThumbnail(
                                    model = PhotoSource.model(context, p),
                                    displayName = p.displayName,
                                    modifier = Modifier.fillMaxSize(),
                                )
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
                            }
                        }
                    }
                }
            }

            // 悬浮液态玻璃顶栏
            Box(modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth()) {
                if (selectionMode) {
                    SelectionBar(
                        count = selectedIds.size,
                        backdrop = albumBackdrop,
                        onSelectAll = { selectedIds = photos.map { it.id }.toSet() },
                        onDelete = {
                            val targets = photos.filter { it.id in selectedIds }
                            if (targets.isNotEmpty()) onDeletePhotos(targets)
                        },
                        onCancel = {
                            selectionMode = false
                            selectedIds = emptySet()
                        },
                    )
                } else {
                    YingceGlass.LiquidGlassSurface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        shape = RoundedCornerShape(28.dp),
                        backdrop = albumBackdrop,
                        blurRadius = 10.dp,
                        elevation = 12.dp,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButtonCompact("←") { onBack() }
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = albumName,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = if (photos.isEmpty()) "空相册" else "${photos.size} 张",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            GlassIconButton("筛选", useBackdrop = false) { onFilter() }
                            Spacer(Modifier.width(6.dp))
                            Box {
                                GlassIconButton("导入", useBackdrop = false) { topImportMenu = true }
                                DropdownMenu(expanded = topImportMenu, onDismissRequest = { topImportMenu = false }) {
                                    DropdownMenuItem(text = { Text("从相册导入（MediaStore）") }, onClick = { topImportMenu = false; onImportGallery() })
                                    DropdownMenuItem(text = { Text("从文件管理导入（SAF）") }, onClick = { topImportMenu = false; onImportFile() })
                                    DropdownMenuItem(text = { Text("从总相册导入") }, onClick = { topImportMenu = false; onImportFromAll() })
                                    DropdownMenuItem(text = { Text("从文件夹导入（整个目录）") }, onClick = { topImportMenu = false; onImportFolder() })
                                }
                            }
                        }
                    }
                }
            }

            if (!selectionMode) {
                // 左下角：液态翡翠玻璃悬浮「分享」按钮
                Box(modifier = Modifier.align(Alignment.BottomStart).padding(start = 20.dp, bottom = 24.dp)) {
                    YingceGlass.LiquidGlassButton(
                        onClick = {
                            if (photos.isEmpty()) {
                                shareStatus = "相册里还没有照片"
                            } else if (!sharing && !saving && !zipping) {
                                shareMenu = true
                            }
                        },
                        modifier = Modifier.height(50.dp),
                        shape = CircleShape,
                        backdrop = albumBackdrop,
                        blurRadius = 10.dp,
                        elevation = 14.dp,
                        accentTint = MaterialTheme.colorScheme.primary,
                    ) {
                        Text(
                            text = when {
                                sharing -> "准备中…"
                                saving -> "处理中…"
                                zipping -> if (zipProgress.isNotEmpty()) "打包 $zipProgress" else "打包中…"
                                else -> "分享"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 24.dp),
                        )
                    }
                    DropdownMenu(expanded = shareMenu, onDismissRequest = { shareMenu = false }) {
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text("微信发送图片", fontWeight = FontWeight.Medium)
                                    Text("整册多图；微信端可能压缩画质", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            },
                            onClick = {
                                shareMenu = false
                                sharing = true
                                shareStatus = null
                                val targets = photos
                                scope.launch {
                                    val prepared = ShareToWeChat.prepare(context, targets)
                                    val sent = if (prepared.sendable) ShareToWeChat.send(context, prepared.uris) else false
                                    sharing = false
                                    shareStatus = when {
                                        !prepared.sendable -> "读不到原图（可能已被移动或删除）"
                                        !sent -> "没有可用的分享目标"
                                        prepared.skipped > 0 -> "已发送 ${prepared.uris.size} 张（${prepared.skipped} 张读不到原图，已跳过）"
                                        else -> "已交给微信 ${prepared.uris.size} 张（是否压缩由微信决定）"
                                    }
                                }
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text("压缩包发送", fontWeight = FontWeight.Medium)
                                    Text(
                                        "原图不压缩无密码打包为「${AlbumShare.safeZipBaseName(albumName)}.zip」，发微信后自动删除",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                            onClick = {
                                shareMenu = false
                                zipping = true
                                zipProgress = "0/${photos.size}"
                                shareStatus = null
                                val targets = photos
                                val name = albumName
                                scope.launch {
                                    val (zipFile, count) = AlbumShare.zipOriginal(context, targets, name) { done, total ->
                                        zipProgress = "$done/$total"
                                    }
                                    zipping = false
                                    zipProgress = ""
                                    if (zipFile == null || count == 0) {
                                        shareStatus = "打包失败：读不到原图"
                                        return@launch
                                    }
                                    val intent = AlbumShare.buildSendFileIntent(context, zipFile, "application/zip")
                                    if (intent == null) {
                                        runCatching { zipFile.delete() }
                                        AlbumShare.cleanupShareZips(context)
                                        shareStatus = "无法创建分享链接"
                                        return@launch
                                    }
                                    pendingDeleteZip = zipFile
                                    val launched = runCatching {
                                        zipShareLauncher.launch(intent)
                                        true
                                    }.getOrDefault(false)
                                    if (!launched) {
                                        runCatching { zipFile.delete() }
                                        pendingDeleteZip = null
                                        AlbumShare.cleanupShareZips(context)
                                        shareStatus = "没有可用的分享目标"
                                    } else {
                                        shareStatus = "已打包 $count 张原图，返回后自动删除"
                                    }
                                }
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text("保存原图到相册", fontWeight = FontWeight.Medium)
                                    Text("存到 Pictures/影册；微信里选图并勾「原图」，可无损发送", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            },
                            onClick = {
                                shareMenu = false
                                saving = true
                                shareStatus = null
                                val targets = photos
                                scope.launch {
                                    val saved = AlbumShare.saveToGallery(context, targets)
                                    saving = false
                                    shareStatus = if (saved > 0) "已保存 $saved 张到 Pictures/影册" else "保存失败：读不到原图"
                                }
                            },
                        )
                    }
                }

                // 分享状态提示气泡（液态玻璃浮窗，3.2 秒后自动消失）
                shareStatus?.let { msg ->
                    YingceGlass.LiquidGlassSurface(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(start = 24.dp, end = 24.dp, bottom = 88.dp),
                        shape = RoundedCornerShape(16.dp),
                        backdrop = albumBackdrop,
                        blurRadius = 10.dp,
                        elevation = 10.dp,
                    ) {
                        Text(
                            msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                    }
                }

                // 右下角：液态玻璃悬浮「总相册可见性」切换按钮
                YingceGlass.LiquidGlassButton(
                    onClick = onToggleVisible,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 20.dp, bottom = 24.dp)
                        .height(50.dp),
                    shape = CircleShape,
                    backdrop = albumBackdrop,
                    blurRadius = 10.dp,
                    elevation = 14.dp,
                    accentTint = null,
                ) {
                    Text(
                        text = if (visibleInMain) "◉ 总相册可见" else "○ 已隐藏",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (visibleInMain) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun TextButtonCompact(label: String, onClick: () -> Unit) {
    YingceGlass.LiquidGlassButton(
        onClick = onClick,
        modifier = Modifier.size(38.dp),
        shape = CircleShape,
        backdrop = null,
        elevation = 0.dp,
    ) {
        Text(label, style = MaterialTheme.typography.titleMedium)
    }
}

/** 从总相册挑图加入相册。 */
@Composable
fun AlbumPickerScreen(
    photos: List<Photo>,
    albumName: String,
    onConfirm: (Set<Long>) -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    var selected by remember { mutableStateOf(setOf<Long>()) }
    BackHandler(enabled = true) { onCancel() }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Box(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                TextButtonCompact("←", onCancel)
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .height(40.dp)
                        .clip(CircleShape)
                        .background(
                            if (selected.isNotEmpty()) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant,
                        )
                        .clickable(enabled = selected.isNotEmpty()) { onConfirm(selected) }
                        .padding(horizontal = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (selected.isEmpty()) "导入" else "导入 (${selected.size})",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selected.isNotEmpty()) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                text = "加入「$albumName」",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(photos, key = { it.id }) { p ->
                    val on = p.id in selected
                    val tileShape = RoundedCornerShape(12.dp)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .clip(tileShape)
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .then(
                                if (on) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, tileShape)
                                else Modifier.border(0.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), tileShape),
                            )
                            .clickable { selected = if (on) selected - p.id else selected + p.id },
                    ) {
                        SmartThumbnail(
                            model = PhotoSource.model(context, p),
                            displayName = p.displayName,
                            modifier = Modifier.fillMaxSize(),
                        )
                        if (on) {
                            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.24f)))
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
                                Text("✓", style = MaterialTheme.typography.labelSmall, color = Color.White, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 相册成员与显示开关的持久化。 */
object AlbumMembers {
    private const val PREF = "yingce_album_members"

    fun members(context: Context, album: String): Set<Long> =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString("m_$album", "")
            ?.split(',')
            ?.mapNotNull { it.toLongOrNull() }
            ?.toSet()
            ?: emptySet()

    /** 删除相册时清掉成员与显示开关（照片本身不动）。 */
    fun remove(context: Context, album: String) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .remove("m_$album")
            .remove("v_$album")
            .apply()
    }

    fun add(context: Context, album: String, ids: Set<Long>) {
        val merged = members(context, album) + ids
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("m_$album", merged.joinToString(","))
            .apply()
    }

    fun isVisible(context: Context, album: String): Boolean =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean("v_$album", true)

    fun setVisible(context: Context, album: String, visible: Boolean) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putBoolean("v_$album", visible)
            .apply()
    }
}
