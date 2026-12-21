package com.yingce.gallery.ui

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import java.util.concurrent.atomic.AtomicInteger

/**
 * 性能优先护栏：
 * 在解码 HDR 大图、高分辨率图片、RAW（LibRaw）或处于大图/视频查看器时，
 * 自动暂停主界面离屏毛玻璃录制，确保 100% 算力与 GPU 带宽优先服务于图像解码与 HDR 显示。
 */
object GlassPerformance {
    private val heavyDecodeCount = AtomicInteger(0)

    /** 当前是否正在进行重负载解码（RAW / EXR / 16bit HDR TIFF / JXL / 高分辨率 HDR）。 */
    var isHeavyDecodeActive by mutableStateOf(false)
        private set

    /** 查看器全屏打开时挂起底层网格的 GPU 背景录制。 */
    var viewerOpen by mutableStateOf(false)

    /** 活跃重负载计数（供单元测试与诊断日志查询）。 */
    val activeDecodeCount: Int get() = heavyDecodeCount.get()

    /** 是否允许启用实时 GPU 背景模糊。 */
    val allowLiveBackdrop: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !isHeavyDecodeActive && !viewerOpen

    fun beginHeavyDecode() {
        val count = heavyDecodeCount.incrementAndGet()
        if (count > 0 && !isHeavyDecodeActive) {
            isHeavyDecodeActive = true
        }
    }

    fun endHeavyDecode() {
        val count = heavyDecodeCount.updateAndGet { cur -> (cur - 1).coerceAtLeast(0) }
        if (count == 0 && isHeavyDecodeActive) {
            isHeavyDecodeActive = false
        }
    }

    inline fun <T> withHeavyDecode(block: () -> T): T {
        beginHeavyDecode()
        return try {
            block()
        } finally {
            endHeavyDecode()
        }
    }

    /** 仅用于单元测试重置状态。 */
    internal fun resetForTest() {
        heavyDecodeCount.set(0)
        isHeavyDecodeActive = false
        viewerOpen = false
    }
}

/**
 * 零 CPU 回读的 GPU 液态玻璃背景状态。
 *
 * 原理（Android 12+ / API 31+）：
 *  - 内容层通过 `Modifier.liquidGlassSource(state)` 把自身绘制录进 GPU RenderNode（`GraphicsLayer`）；
 *  - 悬浮玻璃控件在自身小裁剪区内平移绘制该 GPU 图层并叠加 `BlurEffect`；
 *  - 全程留在 RenderThread GPU，零 `toImageBitmap()`、零 CPU 缩放拷贝、零闪烁，保住 120fps 滑动帧率。
 */
@Stable
class LiquidGlassBackdropState(
    val layer: GraphicsLayer,
) {
    /** 内容层左上角在窗口中的坐标。 */
    var contentOrigin by mutableStateOf(Offset.Zero)

    /** 局部启用开关（如空态或非滚动页可关闭）。 */
    var localEnabled by mutableStateOf(true)

    /** 综合是否允许实时模糊采样。 */
    val isLiveBlurActive: Boolean
        get() = localEnabled && GlassPerformance.allowLiveBackdrop

    /** 记录内容层已成功录制至少一次。 */
    var hasRecorded by mutableIntStateOf(0)
}

@Composable
fun rememberLiquidGlassBackdropState(): LiquidGlassBackdropState {
    val layer = rememberGraphicsLayer()
    return remember(layer) { LiquidGlassBackdropState(layer) }
}

/**
 * 标记为液态玻璃的底层内容源（如照片网格、相册列表）。
 * 当 [state.isLiveBlurActive] 为 false（重负载解码 / 查看器开启 / API < 31）时，
 * 直接透传 `drawContent()`，零额外离屏开销。
 */
fun Modifier.liquidGlassSource(state: LiquidGlassBackdropState): Modifier =
    this
        .onGloballyPositioned { coords ->
            state.contentOrigin = coords.positionInWindow()
        }
        .drawWithContent {
            if (state.isLiveBlurActive && size.width >= 1f && size.height >= 1f) {
                state.layer.record {
                    this@drawWithContent.drawContent()
                }
                drawLayer(state.layer)
                if (state.hasRecorded == 0) {
                    state.hasRecorded = 1
                }
            } else {
                drawContent()
            }
        }
