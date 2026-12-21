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
| **PNG** | ✅ 完整 | 读 `eXIf`、`iCCP`、`cICP`；**16bit PQ HDR PNG 按 HDR 显示**，网格缩略图经色调映射不再发暗 |
| **AVIF** | ✅ 完整 | 内置 libavif（`avif-coder`），支持 10bit 与 **原生增益图 HDR**（`RGBA_F16` / `RGBA_1010102` 自动回退） |
| **JPEG XL（.jxl）** | ⚠️ 可查看 | 内置 libjxl（`jxl-coder 2.6.1`），按真实像素尺寸解码并提供占位加载；部分非最大兼容 HDR JXL 缩略图受库自身色彩标签问题影响 |
| **OpenEXR（.exr）** | ✅ 可查看 | 内置 tinyexr + zlib；线性浮点 → **BT.2020 PQ `RGBA_F16` HDR 直通** 与正常曝光（`1.0x`）色调映射 |
| **HEIC / HEIF** | ✅ 完整 | ISO-BMFF `meta/iinf/iloc` 解析 EXIF |
| **TIFF**（.tif/.tiff） | ✅ 完整 | 内置解码器：未压缩 / PackBits / Deflate / **LZW（含 Predictor=2）**；8bit 与 **16bit（含 PQ F16 直通）** |
| **DNG** | ✅ | 走 RAW 管线（LibRaw） |
| 各种厂商 RAW | ✅ | 见下节 |
| WebP / GIF / BMP | ⚠️ 视机型 | 交给系统解码器，未做专项验证 |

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
| 播放引擎 | Media3 ExoPlayer（1.11.1），保留 `SurfaceView` 硬件 HDR 直通；支持 `0.5×`–`2×` 倍速、快进/快退 10 秒、点按显隐控制条、全屏及播放异常重试 |
| **多协议 HDR 支持** | **HDR10（ST.2084/PQ）**、**HDR10+（PQ 基础层）**、**HLG（1000/2000 nits）**、**Dolby Vision Profile 8.4 / 8.1**：声明支持 DV 的机型走原生 DV 硬件解码；无 DV 的 HDR 机型自动回退 `video/hevc` 播放 10-bit HLG/HDR10 兼容层；原生 DV 解码器若在运行时异常，自动一次性回退至 HEVC 兼容层 |
| **容器级 HDR 元数据探测** | 内置 `VideoHdrProbe`，通过顶层 MP4/MOV box 跳跃扫描 `moov`（兼容尾置 `moov`），解析 `dvcC`/`dvvC`、`colr`（`nclx`/`nclc`）、`clli`（MaxCLL/MaxFALL）、`mdcv`（母版亮度）与视频编码 FourCC |
| **横屏视频手动旋转** | 当视频实际显示尺寸为横屏（`width > height`）时，控制条提供 `↻ 旋转` 按钮，基于 `ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE` 顺时针 90° 旋转全屏（不切换 TextureView，保留 HDR 直通）；切换视频、返回键或退出查看器自动恢复竖屏 |
| **HDR 视频缩略图** | 按缩放尺寸抽帧并磁盘缓存，避免对系统已映射的 `ARGB_8888` 帧做二次色调映射；HDR 视频右上角标注 `HDR` 角标 |
| **视频详情信息** | 时长、容器、视频编码、分辨率、码率、帧率、帧数、旋转、**HDR 协议、杜比视界配置、MaxCLL/MaxFALL、母版峰值亮度**、可读色彩标准/传递/范围、拍摄时间、音轨、位置 |

---

## 四、HDR 与广色域

**判定依据是文件里的客观元数据，不是猜**：读得到就按读到的来，读不到就按 SDR 处理并在详情里写「未知」。

| 能力 | 支持情况 |
|---|---|
| 判定数据源 | ICC（rXYZ/gXYZ/bXYZ + TRC/cicp）、PNG `cICP`、AVIF/HEIF `colr/nclx` 与 `tmap` 增益图、Ultra HDR XMP、EXR `chromaticities`、JXL 解码色彩空间、MP4/MOV `dvcC`/`dvvC`/`colr`/`clli`/`mdcv` |
| 广色域照片（Display P3 / Adobe RGB） | ✅ 保留源色彩空间显示，不被压成 sRGB |
| **HDR PNG（16bit PQ）** | ✅ 按 `cICP` 判定 HDR，切窗口 HDR 模式；网格缩略图经色调映射保持正常亮度 |
| **HDR JPEG（Ultra HDR 增益图）** | ✅ 按 XMP `hdrgm` 判定 HDR，保留原生 `Bitmap.gainmap` 显示 |
| **HDR AVIF（PQ / 增益图）** | ✅ 内置 libavif（`avif-coder`）解码，保留原生 `Bitmap.gainmap`（`RGBA_F16` / `RGBA_1010102` 自动回退） |
| **HDR TIFF / EXR** | ✅ 16bit PQ TIFF 与线性浮点 OpenEXR 支持 BT.2020 PQ `RGBA_F16` HDR 直通 |
| **HDR JXL** | ⚠️ 可查看；部分非最大兼容 HDR JXL 缩略图受 `jxl-coder 2.6.1` 色彩标签限制 |
| **SDR 屏幕色调映射** | ✅ 内置 `HdrToneMapper` 亮度保持型软肩滚降，SDR 屏幕浏览 HDR 图片/缩略图不再发暗发灰 |
| **HDR 视频播放** | ✅ 多协议直通 + 无 DV 机型 HLG/HDR10 兼容层回退 + 窗口 `COLOR_MODE_HDR` 与亮度拉满，离开恢复 |
| 窗口 HDR 模式 | ✅ 查看时切到 HDR 色彩模式，离开自动恢复（Android 13+） |
| **观看 HDR 时自动提亮** | ✅ 把窗口亮度拉到最高，离开恢复；「应用信息」里可看本机支持的 HDR 类型与峰值亮度 |
| **色域压缩** | ✅ 照片色域比屏幕更宽时，先转换到屏幕色域再显示，避免硬裁偏色 |
| 画面角标 | 查看时右上角标注「HDR」「广色域」「Dolby Vision」「HDR10」「HLG」等协议角标 |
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

**浏览、液态玻璃界面与性能护栏**
- **Apple Liquid Glass（液态玻璃）悬浮交互**：主界面与相册详情采用零 CPU 回读的 GPU 实时磨砂折射（Android 12+ `GraphicsLayer` + 局部 `BlurEffect` + Fresnel 镜面亮边），配合悬浮玻璃顶栏、弹簧滑动双标签停靠栏与独立圆形 `+` 悬浮按钮（按压弹性形变）
- **重负载性能优先护栏（`GlassPerformance`）**：打开查看器或解码 HDR 大图、高分辨率图片、RAW（LibRaw）、EXR、16bit TIFF、JXL 时，自动挂起底层网格的 GPU 背景录制；查看器顶栏胶囊、视频控制胶囊与协议角标均采用零离屏模糊的轻量光学玻璃，保障 100% 硬件 HDR / `SurfaceView` 直通与解码性能
- 默认按**拍摄日期**倒序（最新在最上）；视频按**创建媒体日期**；无日期的排最后
- 大图查看：双指缩放、双击在「适应屏幕 ↔ 100% 像素点对点」间切换、左右滑动翻页
- 长按多选、全选、删除（删除只删 App 内副本与记录，不删手机原图）

**相册**
- 新建 / 长按删除相册（只删分类，照片保留）
- 从总相册挑图加入、从系统相册或文件导入加入
- 「是否在总相册显示」开关（隐藏相册独占的照片不出现在总相册）
- 相册卡片展示封面缩略图与实时张数，支持隐藏相册角标
- 相册内分享：
  - **微信发送图片**：一次把整册多图交给微信（是否压缩由微信决定）
  - **压缩包发送**：将整册原图以「不压缩（STORED）、无密码」方式打包为 `<相册名>.zip` 发送至微信好友，分享返回后或下次启动自动删除，不留缓存
  - **保存原图到相册**：存至 `Pictures/影册`，便于在微信内勾选原图发送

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
| 体积 | 约 61 MB（含 libraw / libavif / libjxl / tinyexr 原生库） |
| 权限 | `READ_MEDIA_IMAGES` / `READ_MEDIA_VIDEO`、`ACCESS_MEDIA_LOCATION`（可选）、`INTERNET`（仅更新检查）、`REQUEST_INSTALL_PACKAGES`（安装更新） |

---

## 七、构建

| 工具 | 版本 |
|---|---|
| JDK | 21 |
| Android SDK | compileSdk 37 / targetSdk 36，build-tools 36.0.0 |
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
| AndroidX Media3 (ExoPlayer) | 1.11.1 | Apache-2.0 |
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
| 部分非最大兼容 HDR JXL | 受上游 `jxl-coder 2.6.1` 内部色彩空间标签一致性限制，个别非最大兼容 HDR JXL 缩略图仍可能偏色或过曝 |
| 部分 AVIF 的 F16 配置 | 部分 10bit Rec.2020/P3 AVIF 在 F16 配置下触发系统色彩空间范围限制，已自动回退到 10bit `RGBA_1010102` 保留增益图显示 |
| HDR10+ 动态元数据角标 | 当前按容器 `colr` 识别为 `HDR10 (PQ)`，尚未解析 `mdat` 内 HEVC SEI（ITU-T T.35）动态元数据以显示独立 `HDR10+` 角标 |
| Dolby Vision Profile 5 | Profile 5 不含 HLG/HDR10 兼容基础层，无 DV 硬件解码器的设备无法通过 HEVC 兼容层还原本色 |
| EXR 极端高光场景 | 已支持 PQ `RGBA_F16` 直通与正常曝光色调映射，但极复杂场景尚未做参考显示器逐像素校色 |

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

## 十三、致谢与实测机型

| 角色 | 说明 |
|---|---|
| 作者 | **Галин** |
| 开发协助 | DeepSeek 系列模型、Gemini（Google Antigravity） |
| 应用图标 | **Ho Wing Own** |

### 实测机型与验证范围

| 机型 | 系统与屏幕 HDR 能力 | 已验证内容 |
|---|---|---|
| **三星 Galaxy S24 Ultra（`SM-S9280`）** | Android 16，支持 HDR10 / HLG / HDR10+（无 Dolby Vision） | 液态玻璃 120fps 滑动基准（655 帧 1.22% 抖动、0 Missed Vsync）、Ultra HDR JPEG、16bit HDR PNG 缩略图与显示、10bit/增益图 AVIF、未压缩/Deflate/LZW TIFF、OpenEXR、JXL、12MP Bayer DNG RAW、50MP 高分辨率图、8 段多协议 HDR 视频（含 DV Profile 8.4 走 HLG 兼容层硬解）、视频缩略图与 `HDR` 角标、横屏手动顺时针旋转、详情面板、无压缩 ZIP 分享微信 |
| **红米 Note 12 Turbo（`23049RAD8C`）** | Android 15，支持 Dolby Vision / HDR10 / HLG / HDR10+ | 8 段多协议 HDR 视频（含 DV Profile 8.4 原生 `c2.dolby.decoder.hevc` 硬解及运行时回退保护）、视频缩略图与 `HDR` 角标、横屏手动顺时针旋转 |
| **OPPO Find X10 Pro Max** | 前序版本实测设备 | 厂商 RAW 解码与相机样片预览 |

---

*本软件为个人作品，与任何厂商、机构无隶属关系。应用图标版权归 Ho Wing Own 所有。*
