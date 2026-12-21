package com.yingce.gallery.ui

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.util.Log
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.yingce.gallery.hdr.HdrSupport
import com.yingce.gallery.hdr.VideoHdrProbe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

private val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
private const val TAG_HDR = "YingCeHdr"

/**
 * 构建兼容多协议 HDR 的解码器选择器：
 * - 若设备支持 Dolby Vision：DV 解码器优先，HEVC 解码器兜底。
 * - 若设备不支持 Dolby Vision（如三星 S24U）：对 `video/dolby-vision` 直接返回 HEVC 解码器，
 *   让 Dolby Vision Profile 8.4 / 8.1 等双兼容流以 10-bit HLG / HDR10 基础层硬解直通，
 *   避免解码失败或偏紫绿。
 */
@OptIn(UnstableApi::class)
private fun buildHdrCompatiblePlayer(context: Context, useNativeDv: Boolean): ExoPlayer {
    val selector = MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
        if (mimeType == MimeTypes.VIDEO_DOLBY_VISION) {
            if (!useNativeDv) {
                Log.i(
                    TAG_HDR,
                    "codecSelect mime=$mimeType useNativeDv=false -> [] (Media3 HEVC compat fallback)",
                )
                emptyList()
            } else {
                val dvDecoders = runCatching {
                    MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
                }.onFailure { e ->
                    Log.w(TAG_HDR, "codecSelect dv query failed: ${e::class.java.simpleName}: ${e.message}")
                }.getOrDefault(emptyList())
                Log.i(
                    TAG_HDR,
                    "codecSelect mime=$mimeType useNativeDv=true sec=$requiresSecureDecoder tun=$requiresTunnelingDecoder " +
                        "dvCount=${dvDecoders.size} chosen=${dvDecoders.take(3).joinToString(",") { it.name }}",
                )
                dvDecoders
            }
        } else {
            MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
        }
    }

    val renderersFactory = DefaultRenderersFactory(context)
        .setEnableDecoderFallback(true)
        .setMediaCodecSelector(selector)

    return ExoPlayer.Builder(context, renderersFactory).build()
}

/**
 * 视频播放页（Media3 ExoPlayer）。
 *
 * 兼容策略：
 * - HDR10 / HDR10+ / HLG：直通硬件解码 + 在 HDR 屏上切窗口 `COLOR_MODE_HDR` 与峰值亮度。
 * - Dolby Vision：在声明支持 DV 的设备上走原生 DV 解码器；在无 DV 支持的 HDR 设备上
 *   回退 HEVC 解码器播放 10-bit HLG/HDR10 兼容基础层。
 * - HorizontalPager：仅当前页自动播放并接管窗口 HDR 状态；非当前页立即暂停释放竞争。
 */
@OptIn(UnstableApi::class)
@Composable
fun VideoPlayerPage(
    model: Any,
    isFullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    isRotatedLandscape: Boolean = false,
    onToggleRotateClockwise: () -> Unit = {},
    onStatus: (String) -> Unit,
    isCurrentPage: Boolean = true,
    controlBarBottomPadding: Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val device = remember(context) { HdrSupport.probe(context) }
    val deviceSupportsDv = device.supports(HdrSupport.HDR_TYPE_DOLBY_VISION)
    val deviceSupportsAnyHdr = device.supportedTypes.isNotEmpty()

    var forceHevcFallback by remember(model) { mutableStateOf(false) }
    val useNativeDv = deviceSupportsDv && !forceHevcFallback

    val player = remember(useNativeDv) {
        buildHdrCompatiblePlayer(context, useNativeDv).apply {
            playWhenReady = false
        }
    }

    var probeInfo by remember(model) { mutableStateOf<VideoHdrProbe.Info?>(null) }
    var userWantsPlay by remember(model) { mutableStateOf(true) }
    var isPlaying by remember { mutableStateOf(false) }
    var isHdrTrack by remember(model) { mutableStateOf(false) }
    var protocolBadge by remember(model) { mutableStateOf("") }
    var positionMs by remember(model) { mutableLongStateOf(0L) }
    var durationMs by remember(model) { mutableLongStateOf(0L) }
    var speedIndex by remember { mutableStateOf(SPEEDS.indexOf(1f)) }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    var controlBarVisible by remember { mutableStateOf(true) }
    var errorMessage by remember(model) { mutableStateOf<String?>(null) }
    var retryTick by remember { mutableStateOf(0) }
    var lastReportKey by remember(model) { mutableStateOf("") }
    var lastStatusText by remember(model) { mutableStateOf("") }
    var videoWidth by remember(model) { mutableStateOf(0) }
    var videoHeight by remember(model) { mutableStateOf(0) }
    val isLandscapeVideo = videoWidth > 0 && videoHeight > 0 && videoWidth > videoHeight

    fun inspectTracks(tracks: Tracks, info: VideoHdrProbe.Info?) {
        runCatching {
            val currentDevice = HdrSupport.probe(context)
            val effectiveDevice = if (forceHevcFallback) {
                currentDevice.copy(
                    supportedTypes = currentDevice.supportedTypes.filter { it != HdrSupport.HDR_TYPE_DOLBY_VISION },
                )
            } else {
                currentDevice
            }
            for (group in tracks.groups) {
                if (!group.isSelected && group.length > 0 && tracks.groups.any { it.type == group.type && it.isSelected }) {
                    continue
                }
                for (i in 0 until group.length) {
                    val format = group.getTrackFormat(i)
                    if (format.width <= 0 || format.height <= 0) continue
                    val report = HdrSupport.describeTrack(format, effectiveDevice, info)
                    val key = "${report.width}x${report.height}:${report.mimeType}:${report.transfer}:${report.decision}"
                    if (key != lastReportKey) {
                        lastReportKey = key
                        isHdrTrack = report.isHdr
                        protocolBadge = report.protocolBadge
                        val statusText = "${report.width}×${report.height} · ${report.mimeType ?: "-"} · " +
                            "${report.primaries}/${report.transfer} · ${report.decision}"
                        lastStatusText = statusText
                        if (isCurrentPage) onStatus(statusText)
                        val fileName = (model as? File)?.name ?: model.toString().substringAfterLast('/')
                        Log.i(
                            TAG_HDR,
                            "track file=$fileName mime=${format.sampleMimeType} ${format.width}x${format.height} " +
                                "primaries=${report.primaries} transfer=${report.transfer} range=${report.range} " +
                                "bitdepth=${report.bitDepth} hdr=${report.isHdr} badge=${report.protocolBadge} " +
                                "supports=${report.deviceSupports} dvCompat=${report.dvFallbackAsCompatLayer} " +
                                "probe=${VideoHdrProbe.protocolLabel(info)} -> ${report.decision}",
                        )
                    }
                }
            }
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                inspectTracks(tracks, probeInfo)
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoWidth = videoSize.width
                    videoHeight = videoSize.height
                    Log.i(TAG_HDR, "videoSize=${videoSize.width}x${videoSize.height} file=${(model as? File)?.name ?: model}")
                }
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlayerError(error: PlaybackException) {
                val fileName = (model as? File)?.name ?: model.toString().substringAfterLast('/')
                val errText = "${error.cause?.message.orEmpty()} ${error.message.orEmpty()}"
                if (!forceHevcFallback &&
                    error.errorCodeName.contains("DECOD") &&
                    (probeInfo?.isDolbyVision == true || errText.contains("dolby", ignoreCase = true))
                ) {
                    Log.w(
                        TAG_HDR,
                        "dvRuntimeFallback file=$fileName err=${error.errorCodeName} -> switching to HEVC compat layer",
                    )
                    errorMessage = null
                    forceHevcFallback = true
                    return
                }
                val detail = "${error.errorCodeName}: ${error.cause?.message ?: error.message ?: "解码失败"}"
                Log.e(TAG_HDR, "playerError file=$fileName $detail", error)
                errorMessage = "播放失败（${error.errorCodeName}）\n${error.cause?.message ?: error.message ?: "设备不支持此视频格式"}"
                isPlaying = false
                if (isCurrentPage) onStatus("播放失败：${error.errorCodeName}")
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    // 探测容器元数据 + 准备播放
    LaunchedEffect(model, retryTick, player) {
        errorMessage = null
        lastReportKey = ""
        val localFile = when (model) {
            is File -> model.takeIf { it.exists() }
            is String -> File(model).takeIf { it.exists() }
            is Uri -> if (model.scheme == "file") model.path?.let { File(it) }?.takeIf { it.exists() } else null
            else -> null
        }
        val probed = withContext(Dispatchers.IO) { localFile?.let { VideoHdrProbe.probe(it) } }
        probeInfo = probed
        if (probed != null) {
            isHdrTrack = probed.isHdr
            if (probed.isHdr) {
                protocolBadge = VideoHdrProbe.badgeLabel(
                    info = probed,
                    dvFallbackAsHlg = probed.isDolbyVision && !useNativeDv &&
                        ((probed.isDvHlgCompatible && device.supports(HdrSupport.HDR_TYPE_HLG)) ||
                            (probed.isDvHdr10Compatible && device.supports(HdrSupport.HDR_TYPE_HDR10))),
                )
            }
            Log.i(
                TAG_HDR,
                "probe file=${localFile?.name} protocol=${VideoHdrProbe.protocolLabel(probed)} " +
                    "codec=${probed.codecFourCc} p=${probed.primaries} t=${probed.transfer} m=${probed.matrix} " +
                    "dvProfile=${probed.dvProfile} dvBlCompat=${probed.dvBlCompatId} " +
                    "maxCll=${probed.maxCll} maxFall=${probed.maxFall} masterMax=${probed.masteringMaxNits}",
            )
        }
        val item = MediaItem.fromUri(mediaUri(context, model))
        player.setMediaItem(item)
        player.prepare()
        player.playWhenReady = isCurrentPage && userWantsPlay
        if (isCurrentPage) onStatus("准备播放…")
    }

    // 仅当前页允许播放，滑动离开立即暂停避免多视频并发抢硬件解码器
    LaunchedEffect(isCurrentPage, userWantsPlay, player) {
        player.playWhenReady = isCurrentPage && userWantsPlay
        if (!isCurrentPage && player.isPlaying) {
            player.pause()
        }
    }

    // 刷新轨道信息（处理异步更新或 probe 晚于 onTracksChanged 到达的情况），并在切回当前页时同步状态文字
    LaunchedEffect(probeInfo, isCurrentPage, lastStatusText) {
        if (isCurrentPage) {
            if (lastStatusText.isNotEmpty()) {
                onStatus(lastStatusText)
            }
            if (player.currentTracks.groups.isNotEmpty()) {
                inspectTracks(player.currentTracks, probeInfo)
            }
        }
    }

    LaunchedEffect(player, isCurrentPage) {
        while (isCurrentPage) {
            if (!dragging) {
                positionMs = player.currentPosition.coerceAtLeast(0L)
                durationMs = player.duration.let { if (it > 0) it else 0L }
                isPlaying = player.isPlaying
            }
            if (lastReportKey.isEmpty() && player.currentTracks.groups.isNotEmpty()) {
                inspectTracks(player.currentTracks, probeInfo)
            }
            delay(300)
        }
    }

    LaunchedEffect(isCurrentPage, isHdrTrack, deviceSupportsAnyHdr) {
        if (isCurrentPage) {
            (context as? Activity)?.let { a ->
                val mode = if (isHdrTrack && deviceSupportsAnyHdr) HdrDisplay.Kind.HDR else HdrDisplay.Kind.SDR
                HdrDisplay.applyWindowHdrState(a, mode)
            }
        }
    }

    val tapInteraction = remember { MutableInteractionSource() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(interactionSource = tapInteraction, indication = null) {
                controlBarVisible = !controlBarVisible
            },
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = player
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    keepScreenOn = isCurrentPage && isPlaying
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                }
            },
            update = { view ->
                if (view.player !== player) {
                    view.player = player
                }
                view.keepScreenOn = isCurrentPage && isPlaying
            },
            modifier = Modifier.fillMaxSize(),
        )

        if (isHdrTrack && !isFullscreen && protocolBadge.isNotEmpty()) {
            ViewerColorBadge(badge = protocolBadge, isHdr = true, modifier = Modifier.align(Alignment.TopEnd))
        }

        // 错误提示 + 重试按钮
        val err = errorMessage
        if (err != null) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 28.dp)
                    .background(Color.Black.copy(alpha = 0.78f), RoundedCornerShape(16.dp))
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = err,
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(12.dp))
                Button(onClick = {
                    errorMessage = null
                    userWantsPlay = true
                    retryTick++
                }) {
                    Text("重试")
                }
            }
        }

        // 悬浮液态玻璃控制胶囊（零离屏开销，保留 SurfaceView 硬件 HDR 直通，非全屏时避开底部详情面板把手）
        if (controlBarVisible) {
            YingceGlass.ViewerGlassPill(
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(
                        start = 12.dp,
                        end = 12.dp,
                        bottom = controlBarBottomPadding + 10.dp,
                    ),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = formatTime(if (dragging) dragValue.toLong() else positionMs),
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                        )
                        Slider(
                            value = if (dragging) dragValue else positionMs.toFloat(),
                            onValueChange = {
                                dragging = true
                                dragValue = it
                            },
                            onValueChangeFinished = {
                                player.seekTo(dragValue.toLong())
                                positionMs = dragValue.toLong()
                                dragging = false
                            },
                            valueRange = 0f..(durationMs.coerceAtLeast(1L)).toFloat(),
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                        )
                        Text(
                            text = formatTime(durationMs),
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                onClick = {
                                    if (player.isPlaying) {
                                        userWantsPlay = false
                                        player.pause()
                                    } else {
                                        userWantsPlay = true
                                        player.play()
                                    }
                                    isPlaying = player.isPlaying
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Text(if (isPlaying) "暂停" else "播放", color = Color.White, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                            }
                            TextButton(
                                onClick = {
                                    speedIndex = (speedIndex + 1) % SPEEDS.size
                                    player.setPlaybackSpeed(SPEEDS[speedIndex])
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Text("${SPEEDS[speedIndex]}×", color = Color.White, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                            }
                            TextButton(
                                onClick = { player.seekTo((positionMs - 10_000).coerceAtLeast(0L)) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Text("« 10s", color = Color.White, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                            }
                            TextButton(
                                onClick = { player.seekTo(positionMs + 10_000) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Text("10s »", color = Color.White, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (isLandscapeVideo || isRotatedLandscape) {
                                TextButton(
                                    onClick = onToggleRotateClockwise,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                ) {
                                    Text(
                                        if (isRotatedLandscape) "↻ 竖屏" else "↻ 旋转",
                                        color = Color(0xFFFFC14D),
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                    )
                                }
                            }
                            TextButton(
                                onClick = onToggleFullscreen,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Text(if (isFullscreen) "退出全屏" else "全屏", color = Color.White, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun mediaUri(context: Context, model: Any): Uri = when (model) {
    is Uri -> model
    is File -> Uri.fromFile(model)
    is String -> Uri.parse(model)
    else -> Uri.EMPTY
}

private fun formatTime(ms: Long): String {
    if (ms <= 0) return "00:00"
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(java.util.Locale.US, "%02d:%02d", m, s)
}
