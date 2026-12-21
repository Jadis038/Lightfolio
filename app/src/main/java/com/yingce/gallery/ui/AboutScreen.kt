package com.yingce.gallery.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.yingce.gallery.data.UpdateChecker

/**
 * 应用信息页。
 */
@Composable
fun AboutScreen(
    onBack: () -> Unit,
    onShowUpdate: (UpdateChecker.UpdateInfo) -> Unit = {},
    onOpenStorageDir: () -> Unit = {},
    onImportFolder: () -> Unit = {},
) {
    BackHandler(enabled = true) { onBack() }
    val ctx = LocalContext.current
    val storagePath = remember(ctx) { AppStorage.displayPath(ctx) }
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 4.dp, bottom = 10.dp),
            ) {
                YingceGlass.LiquidGlassButton(
                    onClick = onBack,
                    modifier = Modifier.size(40.dp),
                    shape = CircleShape,
                    elevation = 6.dp,
                ) {
                    Text("←", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    "应用信息",
                    style = MaterialTheme.typography.headlineMedium,
                )
            }
            Spacer(Modifier.height(6.dp))

            AboutCard("关于影·册") {
                InfoLine("此软件由Галин制作")
                InfoLine("此软件由DeepSeek 系列模型、Gemini（Google Antigravity）协助制作")
                InfoLine("软件图标来自Ho Wing Own")
                InfoLine("实测机型：")
                InfoLine("SAMSUNG Galaxy S24 Ultra（Android 16）、Redmi Note 12 Turbo（Android 15）、OPPO Find X10 Pro Max")
                Spacer(Modifier.height(10.dp))
                InfoLine("已实测支持的 RAW：")
                InfoLine("佳能 5D3、尼康 Z8、大疆 Air3、索尼 α6700、OPPO Find X10 Pro Max、三星 S24 Ultra")
                Spacer(Modifier.height(10.dp))
                InfoLine("已支持的照片与 HDR 视频：")
                InfoLine("照片：JPEG（含 Ultra HDR）、PNG（含 16bit PQ HDR）、AVIF（10bit/增益图）、JXL、OpenEXR（PQ F16 直通）、HEIC、TIFF（未压缩/PackBits/Deflate/LZW 含 16bit PQ）")
                InfoLine("视频：HDR10、HDR10+、HLG（1000/2000 nits）、Dolby Vision Profile 8.4/8.1（原生硬解及无 DV 机型 HEVC 兼容层自动回退）")
            }

            AboutCard("版本与更新") {
                InfoLine("版本：${UpdateChecker.localVersionName(ctx)}")
                Spacer(Modifier.height(8.dp))
                ManualUpdateCheckSection(onFound = onShowUpdate)
                Spacer(Modifier.height(8.dp))
                Text(
                    "联网说明：本软件唯一的联网用途是检查更新（访问 GitHub）。" +
                        "关闭「启动自动检查」后，App 不会发起任何网络请求。" +
                        "不收集、不上传任何个人数据。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            AboutCard("本机屏幕") {
                Text(
                    ScreenCapability.read(ctx).summary(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "查看 HDR 图片时会自动把屏幕亮度调到最高，退出后恢复。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            AboutCard("存储与批量导入") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onOpenStorageDir) { Text("打开 App 存储目录") }
                    TextButton(onClick = onImportFolder) { Text("从文件夹批量导入") }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "照片目录：$storagePath",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "说明：这是 App 私有目录，Android 不允许文件管理器直接打开（系统限制）。" +
                        "「打开 App 存储目录」会尽力唤起文件管理器的应用专属目录，部分机型会失败。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "批量导入请用「从文件夹批量导入」：先把照片拷到任意文件夹（如 Download/影册），" +
                        "再选该文件夹，App 会递归读取全部图片一次性导入。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun AboutCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.92f))
            .border(
                width = 0.9.dp,
                brush = Brush.linearGradient(
                    listOf(
                        Color.White.copy(alpha = 0.24f),
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
                        Color.White.copy(alpha = 0.14f),
                    ),
                ),
                shape = shape,
            )
            .padding(18.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        content()
    }
}

@Composable
private fun InfoLine(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(vertical = 4.dp),
    )
}
