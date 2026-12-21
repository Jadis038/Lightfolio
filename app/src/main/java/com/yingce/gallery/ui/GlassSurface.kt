package com.yingce.gallery.ui

import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Apple Liquid Glass（液态玻璃）渲染原语。
 *
 * 视觉层次（全 GPU 矢量 + 硬件模糊，零 CPU 位图分配）：
 *  1. 实时 GPU 磨砂折射层（API 31+ 且非重负载解码期）：平移绘制底层 `GraphicsLayer` + `BlurEffect(TileMode.Clamp)`
 *  2. 液态玻璃通透色调层：垂直光学梯度（顶部轻透高光 → 通透主体 → 底部微弱环境回光）
 *  3. Fresnel 镜面高光描边：左上锐利玻璃反光 → 中部通透 → 右下柔和二次折射
 *  4. 悬浮阴影 + 按压弹性形变（Liquid Glass 触感反馈）
 *
 * 性能兜底：
 *  - 当 `backdrop == null` 或处于 RAW / HDR / 高分辨率解码期（`GlassPerformance.allowLiveBackdrop == false`）时，
 *    自动关闭离屏模糊，保持高质感半透明光学玻璃外观与零额外带宽消耗。
 */
object YingceGlass {

    /**
     * 液态玻璃容器（支持胶囊、大圆角面板、悬浮卡片）。
     */
    @Composable
    fun LiquidGlassSurface(
        modifier: Modifier = Modifier,
        shape: Shape = RoundedCornerShape(24.dp),
        backdrop: LiquidGlassBackdropState? = null,
        blurRadius: Dp = 20.dp,
        elevation: Dp = 10.dp,
        accentTint: Color? = null,
        darkOverride: Boolean? = null,
        highlighted: Boolean = false,
        contentAlignment: Alignment = Alignment.Center,
        content: @Composable BoxScope.() -> Unit,
    ) {
        val isDark = darkOverride ?: isSystemInDarkTheme()
        val liveBlur = backdrop != null &&
            backdrop.isLiveBlurActive &&
            backdrop.hasRecorded > 0 &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

        var posInWindow by remember { mutableStateOf(Offset.Zero) }

        val topSheen = when {
            accentTint != null -> accentTint.copy(alpha = if (liveBlur) 0.78f else 0.88f)
            isDark && liveBlur -> Color(0xFFFFFFFF).copy(alpha = if (highlighted) 0.24f else 0.16f)
            isDark -> Color(0xFF232836).copy(alpha = if (highlighted) 0.94f else 0.90f)
            liveBlur -> Color(0xFFFFFFFF).copy(alpha = if (highlighted) 0.88f else 0.72f)
            else -> Color(0xFFFFFFFF).copy(alpha = if (highlighted) 0.96f else 0.93f)
        }
        val bodyTint = when {
            accentTint != null -> accentTint.copy(alpha = if (liveBlur) 0.60f else 0.76f)
            isDark && liveBlur -> Color(0xFF12151E).copy(alpha = if (highlighted) 0.44f else 0.34f)
            isDark -> Color(0xFF141822).copy(alpha = if (highlighted) 0.94f else 0.90f)
            liveBlur -> Color(0xFFF8FAFF).copy(alpha = if (highlighted) 0.56f else 0.42f)
            else -> Color(0xFFFFFFFF).copy(alpha = if (highlighted) 0.96f else 0.92f)
        }
        val bottomBounce = when {
            accentTint != null -> accentTint.copy(alpha = if (liveBlur) 0.70f else 0.84f)
            isDark && liveBlur -> Color(0xFF1E2432).copy(alpha = 0.42f)
            isDark -> Color(0xFF191E2A).copy(alpha = if (highlighted) 0.96f else 0.92f)
            liveBlur -> Color(0xFFE8EEF8).copy(alpha = 0.48f)
            else -> Color(0xFFF3F6FB).copy(alpha = 0.95f)
        }

        val rimBrush = remember(isDark, accentTint, highlighted) {
            when {
                accentTint != null -> Brush.linearGradient(
                    colors = listOf(
                        Color.White.copy(alpha = if (isDark) 0.55f else 0.85f),
                        accentTint.copy(alpha = 0.38f),
                        Color.White.copy(alpha = if (isDark) 0.28f else 0.55f),
                    ),
                )
                isDark -> Brush.linearGradient(
                    colors = listOf(
                        Color.White.copy(alpha = if (highlighted) 0.44f else 0.34f),
                        Color.White.copy(alpha = 0.08f),
                        Color.White.copy(alpha = if (highlighted) 0.26f else 0.18f),
                    ),
                )
                else -> Brush.linearGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.95f),
                        Color(0xFFB8C4D6).copy(alpha = 0.35f),
                        Color.White.copy(alpha = 0.78f),
                    ),
                )
            }
        }

        val shadowSpot = if (isDark) Color.Black.copy(alpha = 0.55f) else Color(0xFF1A2233).copy(alpha = 0.16f)
        val shadowAmbient = if (isDark) Color.Black.copy(alpha = 0.38f) else Color(0xFF1A2233).copy(alpha = 0.10f)

        Box(
            modifier = modifier
                .then(
                    if (elevation > 0.dp) {
                        Modifier.shadow(
                            elevation = elevation,
                            shape = shape,
                            ambientColor = shadowAmbient,
                            spotColor = shadowSpot,
                        )
                    } else Modifier,
                )
                .onGloballyPositioned { coords ->
                    if (backdrop != null) {
                        posInWindow = coords.positionInWindow()
                    }
                }
                .clip(shape),
            contentAlignment = contentAlignment,
        ) {
            // 1. 实时 GPU 磨砂折射层（仅在自身裁剪边界内模糊）
            if (liveBlur) {
                val activeBackdrop = backdrop
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .graphicsLayer {
                            val px = blurRadius.toPx().coerceAtLeast(1f)
                            renderEffect = BlurEffect(px, px, TileMode.Clamp)
                            clip = true
                            this.shape = shape
                        }
                        .drawBehind {
                            val layer = activeBackdrop.layer
                            if (layer.size.width > 0 && layer.size.height > 0) {
                                val dx = activeBackdrop.contentOrigin.x - posInWindow.x
                                val dy = activeBackdrop.contentOrigin.y - posInWindow.y
                                translate(left = dx, top = dy) {
                                    drawLayer(layer)
                                }
                            }
                        },
                )
            }

            // 2. 光学液态通透层 + 顶部折射柔光
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            0f to topSheen,
                            0.28f to bodyTint,
                            1f to bottomBounce,
                        ),
                    ),
            )

            // 3. 镜面 Fresnel 边框
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .border(width = 1.dp, brush = rimBrush, shape = shape),
            )

            content()
        }
    }

    /**
     * 液态玻璃悬浮按钮：内置弹簧按压缩放 + 镜面高光提亮。
     */
    @Composable
    fun LiquidGlassButton(
        onClick: () -> Unit,
        modifier: Modifier = Modifier,
        enabled: Boolean = true,
        shape: Shape = CircleShape,
        backdrop: LiquidGlassBackdropState? = null,
        blurRadius: Dp = 18.dp,
        elevation: Dp = 10.dp,
        accentTint: Color? = null,
        darkOverride: Boolean? = null,
        content: @Composable BoxScope.() -> Unit,
    ) {
        val interaction = remember { MutableInteractionSource() }
        val pressed by interaction.collectIsPressedAsState()
        val scale by animateFloatAsState(
            targetValue = if (pressed && enabled) 0.94f else 1f,
            animationSpec = YingceMotion.bouncy(),
            label = "glassPressScale",
        )

        LiquidGlassSurface(
            modifier = modifier
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    alpha = if (enabled) 1f else 0.55f
                }
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    enabled = enabled,
                    onClick = onClick,
                ),
            shape = shape,
            backdrop = backdrop,
            blurRadius = blurRadius,
            elevation = elevation,
            accentTint = accentTint,
            darkOverride = darkOverride,
            highlighted = pressed,
            contentAlignment = Alignment.Center,
            content = content,
        )
    }

    /** 兼容旧调用的轻量暗色玻璃背景（用于大图/视频查看器中的无离屏悬浮控件）。 */
    @Composable
    fun ViewerGlassPill(
        modifier: Modifier = Modifier,
        shape: Shape = CircleShape,
        accentBorder: Color? = null,
        contentAlignment: Alignment = Alignment.Center,
        content: @Composable BoxScope.() -> Unit,
    ) {
        val rim = remember(accentBorder) {
            if (accentBorder != null) {
                Brush.linearGradient(
                    listOf(
                        accentBorder.copy(alpha = 0.85f),
                        accentBorder.copy(alpha = 0.35f),
                        Color.White.copy(alpha = 0.35f),
                    ),
                )
            } else {
                Brush.linearGradient(
                    listOf(
                        Color.White.copy(alpha = 0.34f),
                        Color.White.copy(alpha = 0.08f),
                        Color.White.copy(alpha = 0.20f),
                    ),
                )
            }
        }
        Box(
            modifier = modifier
                .shadow(
                    elevation = 8.dp,
                    shape = shape,
                    ambientColor = Color.Black.copy(alpha = 0.45f),
                    spotColor = Color.Black.copy(alpha = 0.55f),
                )
                .clip(shape)
                .background(
                    Brush.verticalGradient(
                        0f to Color(0xFF282D3A).copy(alpha = 0.62f),
                        0.35f to Color(0xFF12151D).copy(alpha = 0.66f),
                        1f to Color(0xFF0E1017).copy(alpha = 0.74f),
                    ),
                )
                .border(0.9.dp, rim, shape),
            contentAlignment = contentAlignment,
            content = content,
        )
    }
}
