package com.yingce.gallery.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 更新检查与下载。
 *
 * **这是全项目唯一会发起网络请求的地方。**
 *
 * V1.52 起加入**测速 + 镜像自动切换**：
 *  1. 并发探测若干线路（GitHub 直连 + 国内镜像），记录每个线路的响应耗时
 *  2. 按耗时从快到慢依次尝试，第一个成功解析 version.json 的线路胜出
 *  3. 下载 APK 时优先用胜出线路；**失败或速度停滞**（连续 12 秒没有新数据）自动换下一条线路
 *
 * 用户仍可在「应用信息」里关闭自动检查，关闭后 App 完全不联网。
 */
object UpdateChecker {

    const val REPO = "Jadis038/Lightfolio"

    private const val RAW_HOST = "https://raw.githubusercontent.com/$REPO/main/version.json"

    /** 单条线路的探测超时 */
    private const val PROBE_TIMEOUT_MS = 6000L

    /** 判定"慢"的阈值：超过这个耗时会优先尝试镜像 */
    const val SLOW_THRESHOLD_MS = 2500L

    /**
     * 一条线路：
     * - [jsonUrl] 用来取 version.json
     * - [wrap] 把任意 GitHub 链接改写为该线路的等价地址
     * - [supportsReleases] 是否支持 Release 资产（raw 镜像通常只支持源码文件）
     */
    data class Mirror(
        val name: String,
        val jsonUrl: String,
        val wrap: (String) -> String,
        val supportsReleases: Boolean = true,
    )

    /**
     * 候选线路。顺序不重要——实测耗时决定优先级。
     *
     * 这些地址是**实测筛选**过的（2026-12 在目标网络环境里跑过）：
     * - 直连：部分地区/时段 TLS 会失败，但通了就是最快的
     * - gh-proxy.com：实测 JSON 与 Release 资产都能取（200，大小一致）
     * - ghproxy.net：偶发超时，保留作次选
     * - jsDelivr：只能取仓库文件（不支持 Release 资产），作最后的 JSON 兜底
     */
    fun mirrors(): List<Mirror> = listOf(
        Mirror(
            name = "GitHub 直连",
            jsonUrl = RAW_HOST,
            wrap = { it },
            supportsReleases = true,
        ),
        Mirror(
            name = "gh-proxy.com",
            jsonUrl = "https://gh-proxy.com/$RAW_HOST",
            wrap = { "https://gh-proxy.com/$it" },
            supportsReleases = true,
        ),
        Mirror(
            name = "ghproxy.net",
            jsonUrl = "https://ghproxy.net/$RAW_HOST",
            wrap = { "https://ghproxy.net/$it" },
            supportsReleases = true,
        ),
        Mirror(
            name = "jsDelivr",
            jsonUrl = "https://cdn.jsdelivr.net/gh/$REPO@main/version.json",
            wrap = { it },
            supportsReleases = false,
        ),
    )

    data class UpdateInfo(
        val versionName: String,
        val notes: String,
        /** 下载候选地址（按线路速度排序） */
        val downloadUrls: List<String>,
        val sizeBytes: Long,
        val sha256: String?,
        /** 本次使用的线路名 */
        val sourceLabel: String,
        /** 胜出线路的耗时（毫秒） */
        val latencyMs: Long,
    ) {
        val apkUrl: String get() = downloadUrls.firstOrNull().orEmpty()
    }

    /** 测速结果（body 为拿到的 version.json 原文，失败为 null） */
    data class Probe(val mirror: Mirror, val latencyMs: Long, val body: String?)

    /** 版本号比较：抽取出所有数字段，逐段比大小（1.52 > 1.51）。 */
    object Versions {
        fun parts(v: String): List<Int> =
            Regex("\\d+").findAll(v).mapNotNull { it.value.toIntOrNull() }.toList()

        fun isNewer(remote: String, local: String): Boolean {
            val a = parts(remote)
            val b = parts(local)
            if (a.isEmpty()) return false
            val n = maxOf(a.size, b.size)
            for (i in 0 until n) {
                val x = a.getOrElse(i) { 0 }
                val y = b.getOrElse(i) { 0 }
                if (x != y) return x > y
            }
            return false
        }
    }

    fun localVersionName(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull() ?: "V0.0"

    /**
     * 并发探测所有线路，返回按耗时升序的结果（失败的线路不出现）。
     */
    suspend fun probeAll(): List<Probe> = coroutineScope {
        val jobs = mirrors().map { m ->
            async(Dispatchers.IO) {
                val started = System.currentTimeMillis()
                val body = withTimeoutOrNull(PROBE_TIMEOUT_MS) {
                    runCatching { httpGet(m.jsonUrl, PROBE_TIMEOUT_MS.toInt()) }.getOrNull()
                }
                if (body == null) null else Probe(m, System.currentTimeMillis() - started, body)
            }
        }
        jobs.mapNotNull { it.await() }.sortedBy { it.latencyMs }
    }

    /**
     * 检查更新。返回 null 表示"已是最新"。全部线路失败时抛最后一个异常。
     */
    /**
     * 检查更新：返回 null 表示"已是最新"。
     *
     * 关键点：**不能只信最快那条线路**。镜像会缓存 version.json，
     * 刚发版时最快的镜像可能还返回旧版本号。所以这里把所有线路的响应都解析一遍，
     * **取版本号最高的一条**；版本相同时再取耗时最短的。
     */
    suspend fun check(context: Context): UpdateInfo? = withContext(Dispatchers.IO) {
        val local = localVersionName(context)
        val probes = probeAll()
        if (probes.isEmpty()) throw IllegalStateException("无法连接更新服务器（直连与镜像均不可用）")

        data class Parsed(val probe: Probe, val version: String)

        val parsed = probes.mapNotNull { p ->
            val body = p.body ?: return@mapNotNull null
            val v = runCatching { JSONObject(body).optString("version", "") }.getOrDefault("")
            if (v.isBlank()) null else Parsed(p, v)
        }
        if (parsed.isEmpty()) throw IllegalStateException("线路返回的内容不是有效的更新信息")

        // 按耗时升序遍历，遇到更高的版本号就替换 —— 结果：版本最高优先，同版本取最快
        var best: Parsed? = null
        for (p in parsed.sortedBy { it.probe.latencyMs }) {
            val cur = best
            if (cur == null || Versions.isNewer(p.version, cur.version)) best = p
        }
        val winner = best ?: throw IllegalStateException("线路返回的内容不是有效的更新信息")

        if (!Versions.isNewer(winner.version, local)) return@withContext null
        buildInfo(winner.probe, local)
    }

    private fun buildInfo(probe: Probe, local: String): UpdateInfo? {
        val mirror = probe.mirror
        val obj = JSONObject(probe.body ?: return null)
        val remote = obj.optString("version", "")
        if (remote.isBlank()) return null
        if (!Versions.isNewer(remote, local)) return null

        val originalApk = obj.optString("apkUrl", "")
        if (originalApk.isBlank()) return null

        // 候选下载地址：胜出线路优先，其余线路依次兜底
        val urls = LinkedHashSet<String>()
        if (mirror.supportsReleases) {
            urls.add(mirror.wrap(originalApk))
        } else {
            urls.add(originalApk) // 该镜像不支持 Release 资产，退回直连
        }
        for (m in mirrors()) {
            if (!m.supportsReleases) continue
            urls.add(m.wrap(originalApk))
        }

        return UpdateInfo(
            versionName = remote,
            notes = obj.optString("notes", "").trim(),
            downloadUrls = urls.toList(),
            sizeBytes = obj.optLong("sizeBytes", 0L),
            sha256 = obj.optString("sha256", "").ifBlank { null },
            sourceLabel = mirror.name,
            latencyMs = probe.latencyMs,
        )
    }

    /**
     * 下载 APK。按 [UpdateInfo.downloadUrls] 顺序尝试，单条线路失败或停滞会自动换下一条。
     * [onProgress] 回调 (已下载字节, 总字节)；切换线路时进度会从 0 重新开始。
     */
    suspend fun download(
        context: Context,
        info: UpdateInfo,
        onProgress: (Long, Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        if (info.downloadUrls.isEmpty()) error("没有可用的下载地址")

        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val target = File(dir, "yingce-${info.versionName.replace(Regex("[^A-Za-z0-9._-]"), "_")}.apk")

        var lastError: Throwable? = null
        for (url in info.downloadUrls) {
            // 每条线路都重新写文件，避免半截文件被当成完整包
            if (target.exists()) target.delete()
            val attempt = runCatching { downloadFrom(url, target, info.sizeBytes, onProgress) }
            if (attempt.isSuccess) {
                val expected = info.sha256
                if (!expected.isNullOrBlank()) {
                    val actual = sha256Of(target)
                    if (!actual.equals(expected, ignoreCase = true)) {
                        target.delete()
                        lastError = IllegalStateException("校验失败：文件与发布说明中的 SHA-256 不一致（线路 $url）")
                        continue
                    }
                }
                return@withContext target
            }
            lastError = attempt.exceptionOrNull()
            onProgress(0, info.sizeBytes)
        }
        throw lastError ?: IllegalStateException("下载失败")
    }

    private fun downloadFrom(
        url: String,
        target: File,
        expectedSize: Long,
        onProgress: (Long, Long) -> Unit,
    ) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8000
            // 读超时同时充当"停滞检测"：连续 12 秒没有新数据就判定这条线路卡住
            readTimeout = 12000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Lightfolio-Updater")
            setRequestProperty("Accept", "application/octet-stream")
        }
        try {
            val code = conn.responseCode
            if (code != 200 && code != 206) error("HTTP $code")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: expectedSize
            var done = 0L
            conn.inputStream.use { input ->
                target.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        done += n
                        onProgress(done, total)
                    }
                }
            }
            if (done <= 0) error("下载到 0 字节")
        } finally {
            conn.disconnect()
        }
    }

    private fun httpGet(url: String, timeoutMs: Int): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Lightfolio-Updater")
            setRequestProperty("Accept", "application/vnd.github+json, */*")
        }
        try {
            val code = conn.responseCode
            if (code != 200) error("HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    fun sha256Of(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02X".format(it) }
    }

    fun hasInstallPermission(context: Context): Boolean = runCatching {
        context.packageManager.canRequestPackageInstalls()
    }.getOrDefault(true)
}

/** 自动检查开关（默认开启）。关闭后 App 完全不联网。 */
object UpdatePrefs {
    private const val FILE = "yingce_update"
    private const val KEY_AUTO = "auto_check"

    fun isAutoCheckEnabled(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_AUTO, true)

    fun setAutoCheckEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_AUTO, enabled).apply()
    }
}
