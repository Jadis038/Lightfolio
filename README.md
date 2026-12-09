# 影·册（Lightfolio）

一款 Android 摄影作品管理器：**导入、相册、大图查看、读完整元数据、看 RAW、HDR 正确显示**。
默认离线，不收集任何个人数据；唯一的联网用途是检查更新，且可以关闭。

- **应用名**：影·册　**仓库名**：Lightfolio　**包名**：`com.yingce.gallery`
- **作者**：**Галин**
- **开源协议**：[GNU General Public License v3.0](LICENSE)

---

## 一、支持的照片格式

| 格式 | 支持程度 | 说明 |
|---|---|---|
| **JPEG**（.jpg/.jpeg） | ✅ 完整 | 含 ICC 色彩剖面、EXIF、GPS；**Ultra HDR（增益图）按 HDR 显示** |
| **PNG** | ✅ 完整 | 读 `eXIf`、`iCCP`、`cICP`；**16bit PQ HDR PNG 按 HDR 显示** |
| **AVIF** | ✅ 完整 | 内置 libavif（`avif-coder`），支持 10bit 与 **增益图 HDR** |
| **JPEG XL（.jxl）** | ✅ 可查看 | 内置 libjxl（`jxl-coder`），按屏宽 3 倍解码；网格有缩略图 |
| **OpenEXR（.exr）** | ✅ 可查看 | 内置 tinyexr + zlib；线性浮点 → 原色转换 + 曝光归一 + ACES 滚降 |
| **HEIC / HEIF** | ✅ 完整 | ISO-BMFF `meta/iinf/iloc` 解析 EXIF |
| **TIFF**（.tif/.tiff） | ✅ 完整 | 内置解码器：未压缩 / PackBits / Deflate；8bit 与 **16bit** |
| **DNG** | ✅ | 走 RAW 管线（LibRaw） |
| 各种厂商 RAW | ✅ | 见下节 |
| WebP / GIF / BMP | ⚠️ 视机型 | 交给系统解码器，未做专项验证 |
| LZW 压缩的 TIFF | ❌ 不支持 | 内置解码器未实现 LZW |

---

## 二、支持的 RAW

内置 **LibRaw 0.22.3**（JNI，动态库），支持厂商 RAW 的**内嵌预览**与**整幅解码**，按内存自适应降采样。

| 项目 | 内容 |
|---|---|
| 已实测机型 | 佳能 5D Mark III、尼康 Z8、大疆 Air 3、索尼 α6700、OPPO Find X10 Pro Max、三星 S24 Ultra |
| 通用支持 | CR2 / CR3 / NEF / ARW / RAF / ORF / RW2 / PEF / SRW / X3F / DNG 等 LibRaw 支持的格式 |
| 方向 | 按 EXIF `Orientation` 纠正，整幅解码与内嵌预览共用同一套逻辑 |

---

## 三、支持的视频

| 项目 | 内容 |
|---|---|
| 播放 | 系统解码器支持的容器/编码（H.264 / HEVC / AV1 / VP9 等，取决于机型） |
| 视频信息 | 时长、分辨率、码率、帧率、帧数、旋转、色彩标准/传递/范围、拍摄时间、音轨、位置 |

---

## 四、HDR 与广色域

**判定依据是文件里的客观元数据，不是猜**：读得到就按读到的来，读不到就按 SDR 处理并在详情里写「未知」。

| 能力 | 支持情况 |
|---|---|
| 判定数据源 | ICC（rXYZ/gXYZ/bXYZ + TRC/cicp）、PNG `cICP`、AVIF/HEIF `colr/nclx` 与 `tmap` 增益图、Ultra HDR XMP、EXR `chromaticities`、JXL 解码色彩空间 |
| 广色域照片（Display P3 / Adobe RGB） | ✅ 保留源色彩空间显示，不被压成 sRGB |
| **HDR PNG（16bit PQ）** | ✅ 按 `cICP` 判定 HDR，切窗口 HDR 模式 |
| **HDR JPEG（Ultra HDR 增益图）** | ✅ 按 XMP `hdrgm` 判定 HDR |
| **HDR AVIF（PQ / 增益图）** | ✅ 内置 libavif 解码，支持 F16 输出 |
| **HDR JXL / EXR** | ⚠️ 可查看；JXL 的 HDR 信息在解码阶段会被库转成 sRGB，EXR 走线性→SDR 色调映射 |
| 窗口 HDR 模式 | ✅ 查看时切到 HDR 色彩模式，离开自动恢复（Android 13+） |
| **观看 HDR 时自动提亮** | ✅ 把窗口亮度拉到最高，离开恢复；「应用信息」里可看本机支持的 HDR 类型与峰值亮度 |
| **色域压缩** | ✅ 照片色域比屏幕更宽时，先转换到屏幕色域再显示，避免硬裁偏色 |
| 画面角标 | 查看时右上角标注「HDR」或「广色域」 |
| **色彩信息** | 详情面板「色彩」段显示：色彩空间 / 传输函数 / 位深 / 是否 HDR，并注明检测来源 |

---
## 五、功能

**导入**
- 从系统相册按**相册分组**浏览、多选导入（不再是"只分照片/视频"）
- 从文件管理导入任意格式（SAF）
- **从文件夹批量导入**：选一个文件夹，递归读取其中全部图片/视频一次性导入
- 默认**复制**到 App 私有目录，不改动原文件；也支持"仅引用"模式
- 自动去重（同名 + 同大小）、导入前校验剩余空间
- Android 10+ 申请 `ACCESS_MEDIA_LOCATION` 以读取**未脱敏**的原始 GPS

**浏览与查看**
- 默认按**拍摄日期**倒序（最新在最上）；视频按**创建媒体日期**；无日期的排最后
- 大图查看：双指缩放、双击在「适应屏幕 ↔ 100% 像素点对点」间切换、左右滑动翻页
- 长按多选、全选、删除（删除只删 App 内副本与记录，不删手机原图）

**相册**
- 新建 / 长按删除相册（只删分类，照片保留）
- 从总相册挑图加入、从系统相册或文件导入加入
- 「是否在总相册显示」开关（隐藏相册独占的照片不出现在总相册）
- 相册内分享：点一次直接发整个相册到微信（多图一次送出）

**元数据（自研 EXIF 引擎）**
- 不依赖系统 `ExifInterface`，支持 JPEG APP1 / TIFF 原生 / HEIC·AVIF（ISO-BMFF）/ PNG `eXIf` / 厂商 RAW 结构 + 通用 TIFF 扫描
- 展示：机型、镜头、焦段、光圈、快门、ISO、曝光补偿、拍摄时间、尺寸、方向、位置（经纬度 + 海拔 + 离线行政区）及 50 余项扩展标签
- 位置 → 行政区使用**内置离线行政区划库**本地匹配，坐标不上传

**更新**
- 启动自动检查（可在应用信息里关闭，关闭后完全不联网）
- 并发测速多条线路（GitHub 直连 / gh-proxy / ghproxy / jsDelivr），慢或不通自动切换
- 下载后核对 SHA-256，再调起系统安装器

---

## 六、兼容性

| 项目 | 要求 |
|---|---|
| 最低系统 | **Android 10（API 29）** |
| 编译/目标 | compileSdk 37 / targetSdk 36 |
| 架构 | **arm64-v8a** |
| 页面大小 | 支持 **16 KB** 页对齐 |
| 体积 | 约 58 MB（含 libraw / libavif / libjxl / tinyexr 原生库） |
| 权限 | `READ_MEDIA_IMAGES` / `READ_MEDIA_VIDEO`、`ACCESS_MEDIA_LOCATION`（可选）、`INTERNET`（仅更新检查）、`REQUEST_INSTALL_PACKAGES`（安装更新） |

---

## 七、构建

| 工具 | 版本 |
|---|---|
| JDK | 21 |
| Android SDK | compileSdk / targetSdk 36，build-tools 36.0.0 |
| NDK | 29.0.14206865（仅编译 JNI） |
| Gradle | 8.14.3（仓库自带 wrapper） |
| AGP / Kotlin | 8.13.2 / 2.3.21 |

```bash
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

原生库编译见 [docs/BUILD_NATIVE.md](docs/BUILD_NATIVE.md)。工程路径需为纯 ASCII。

---

## 八、第三方组件

| 组件 | 版本 | 许可证 |
|---|---|---|
| AndroidX / Jetpack Compose (Material3) | BOM 2026.06.01 | Apache-2.0 |
| AndroidX Room | 2.8.5 | Apache-2.0 |
| Kotlin / Coroutines | 2.3.21 | Apache-2.0 |
| Coil | 3.5.0 | Apache-2.0 |
| **LibRaw** | **0.22.3** | **LGPL-2.1**（动态链接，未修改源码） |
| **libavif**（`awxkee/avif-coder`） | 3.0.2 | Apache-2.0 |
| **libjxl**（`awxkee/jxl-coder`） | 2.6.1 | Apache-2.0 |
| **tinyexr** + **zlib** | 1.0.1 / 系统 | MIT / zlib |
| 行政区划数据 `assets/admin_cn.bin` | — | 由公开行政区划资料整理生成 |

LibRaw 以动态库形式链接并随包提供；使用者可用自行编译的 `libraw.so` 替换，源码见 <https://www.libraw.org/>。

---

## 九、隐私

1. 唯一的联网行为是检查更新（读本仓库 `version.json`、按需下载安装包），可在应用信息里关闭。
2. 不集成统计、崩溃上报、广告、推送 SDK；不上报任何用户数据。
3. 照片、元数据、数据库均在应用私有目录，卸载即删除。
4. 地理位置仅在本机参与行政区匹配，不上传。
5. 更新包安装前核对 SHA-256。

> 任何联网都会让 GitHub 看到请求方 IP，这是网络协议决定的。介意请关闭自动检查。

---

## 十、已知限制

这些是**确实还没做到**的，写在这里而不是藏起来：

| 限制 | 说明 |
|---|---|
| LZW 压缩的 TIFF | 内置解码器未实现 LZW |
| EXR 的高光/色彩准确性 | 已做原色矩阵转换 + 分位曝光 + ACES 滚降，但**未在真机上逐个文件比对过**，部分文件仍可能偏色或丢高光 |
| JXL 的 HDR | 解码器会把 Rec.2020 PQ 转成 sRGB，HDR 信息在解码阶段丢失；查看时按 SDR 显示 |
| 部分 AVIF | 3 个测试样本中 2 个在 F16 配置下解码失败，会回退系统解码器（可能失败） |
| SDR 屏显示 HDR 图 | 只做了"判 HDR + 色域压缩到屏幕"，真正的 HDR 高光滚降为 SDR 的完整策略尚未实现 |
| OpenEXR 以外的 HDR 视频 | 未做 |

---
## 十一、法律责任与免责声明

1. 本软件按 **GPL-3.0** 协议「**按原样**」提供，不附带任何明示或暗示的担保。
2. 使用本软件产生的任何直接或间接损失（数据丢失、文件损坏、误删除等），作者不承担责任。
3. 「删除」只删 App 私有目录内的副本与数据库记录，**不会删除手机相册中的原文件**；但**卸载应用会清除 App 私有目录内的副本**。
4. 用户应自行确保对所处理照片拥有合法权利；处理他人作品、隐私照片或受版权保护内容的法律责任由使用者承担。
5. 内置行政区划数据仅用于本地坐标到地名的近似匹配，**不作为测绘或行政依据**。
6. 更新包仅从本仓库 Release 获取并校验 SHA-256，作者不对网络劫持、运营商劫持或用户自行安装的第三方包负责。
7. 第三方组件遵循各自许可证；若本声明与 GPL-3.0 正文冲突，以 GPL-3.0 正文为准。

---

## 十二、开源协议

**GNU General Public License v3.0**，全文见 [LICENSE](LICENSE)。

- ✅ 可自由使用、复制、修改、分发，可商用
- ⚠️ 分发修改版时须以同样协议公开源码，并保留版权声明与协议文本
- ⚠️ 不提供担保

---

## 十三、致谢

| 角色 | 说明 |
|---|---|
| 作者 | **Галин** |
| 开发协助 | DeepSeek 系列模型 |
| 应用图标 | **Ho Wing Own** |
| 测试机型 | OPPO Find X10 Pro Max、SAMSUNG Galaxy S24 Ultra |

---

*本软件为个人作品，与任何厂商、机构无隶属关系。应用图标版权归 Ho Wing Own 所有。*
