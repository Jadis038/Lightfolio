package com.yingce.gallery

import com.yingce.gallery.data.UpdateChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 线路与镜像改写：更新可用性依赖这里，必须可回归。 */
class MirrorRoutingTest {

    private val apk = "https://github.com/Jadis038/Lightfolio/releases/download/v1.52/yingce-v1.52.apk"

    @Test
    fun hasDirectAndMirrorRoutes() {
        val names = UpdateChecker.mirrors().map { it.name }
        assertTrue("应包含直连", names.any { it.contains("直连") })
        assertTrue("应至少有一个镜像", names.any { it.contains("ghproxy") || it.contains("gh-proxy") })
    }

    @Test
    fun directRouteKeepsUrlUntouched() {
        val direct = UpdateChecker.mirrors().first { it.name.contains("直连") }
        assertEquals(apk, direct.wrap(apk))
        assertTrue(direct.supportsReleases)
    }

    @Test
    fun proxyRoutesPrefixGithubUrl() {
        val proxy = UpdateChecker.mirrors().first { it.name == "ghproxy.net" }
        assertEquals("https://ghproxy.net/$apk", proxy.wrap(apk))
        assertTrue(proxy.supportsReleases)
    }

    @Test
    fun rawMirrorDoesNotPretendToServeReleases() {
        val rawMirror = UpdateChecker.mirrors().firstOrNull { !it.supportsReleases }
        assertTrue("应存在明确声明不支持 Release 的线路", rawMirror != null)
    }
}