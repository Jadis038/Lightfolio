package com.yingce.gallery.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * 应用信息页。
 *
 * 文案按用户给定内容原样展示；后续如需补充版本号/许可信息，加在这里。
 */
@Composable
fun AboutScreen(
    onBack: () -> Unit,
    onShowUpdate: (com.yingce.gallery.data.UpdateChecker.UpdateInfo) -> Unit = {},
    onOpenStorageDir: () -> Unit = {},
    onImportFolder: () -> Unit = {},
) {
    // 返回键/侧滑手势先退出本页，不要直接退出应用
    androidx.activity.compose.BackHandler(enabled = true) { onBack() }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val storagePath = remember(ctx) { AppStorage.displayPath(ctx) }
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
        ) {
            TextButton(onClick = onBack) { Text("← 返回") }
            Spacer(Modifier.height(12.dp))
            Text("应用信息", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(24.dp))

            YingceGlass.GlassBox(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Column(modifier = Modifier.padding(20.dp)) {
                    InfoLine("此软件由Галин制作")
                    InfoLine("此软件由DeepSeek v4.1 Flash制作")
                    InfoLine("软件图标来自Ho Wing Own")
                    InfoLine("测试机型：")
                    InfoLine("OPPO Find X10 Pro Max、SAMSUNG Galaxy S24 Ultra")
                    Spacer(Modifier.height(14.dp))
                    InfoLine("已实测支持的RAW：")
                    InfoLine("佳能5D3、尼康Z8、大疆Air3、索尼α6700、OPPO Find X10 Pro Max、三星S24 Ultra")
                    Spacer(Modifier.height(14.dp))
                    InfoLine("已支持的照片格式：")
                    InfoLine("JPEG、PNG、AVIF、HEIC、TIFF（暂不支持LZW压缩的TIFF）")
                }
            }

            // 版本与更新（V1.50 新增：唯一联网功能）
            YingceGlass.GlassBox(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Column(modifier = Modifier.padding(20.dp)) {
                    InfoLine("版本：${com.yingce.gallery.data.UpdateChecker.localVersionName(androidx.compose.ui.platform.LocalContext.current)}")
                    Spacer(Modifier.height(10.dp))
                    ManualUpdateCheckSection(onFound = onShowUpdate)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "联网说明：本软件唯一的联网用途是检查更新（访问 GitHub）。" +
                            "关闭「启动自动检查」后，App 不会发起任何网络请求。" +
                            "不收集、不上传任何个人数据。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 屏幕能力（HDR / 广色域 / 峰值亮度）
            YingceGlass.GlassBox(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Column(modifier = Modifier.padding(20.dp)) {
                    InfoLine("本机屏幕")
                    Spacer(Modifier.height(6.dp))
                    Text(
                        ScreenCapability.read(ctx).summary(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "查看 HDR 图片时会自动把屏幕亮度调到最高，退出后恢复。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 存储目录：方便一次性导入大量文件
            YingceGlass.GlassBox(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Column(modifier = Modifier.padding(20.dp)) {
                    InfoLine("存储与批量导入")
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = onOpenStorageDir) { Text("打开 App 存储目录") }
                        TextButton(onClick = onImportFolder) { Text("从文件夹批量导入") }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "照片目录：${storagePath}",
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
            }
        }
    }
}

@Composable
private fun InfoLine(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(vertical = 8.dp),
    )
}
