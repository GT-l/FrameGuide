package com.frameguide.core.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 检查更新的纯 JVM 逻辑（版本比较 / JSON 解析 / 进度格式化），实现对齐 bookkeeper-app。 */
class GithubUpdateCheckerTest {

    private val sampleBody = """
        {
          "tag_name": "v0.3.0",
          "name": "FrameGuide v0.3.0",
          "assets": [
            {"name": "other.txt", "id": 1, "browser_download_url": "https://example.com/other.txt", "size": 10},
            {"name": "frameguide-release.apk", "id": 42,
             "browser_download_url": "https://github.com/GT-l/FrameGuide/releases/download/v0.3.0/frameguide-release.apk",
             "size": 12345678}
          ]
        }
    """.trimIndent()

    @Test fun validatesReleaseAssetWhenDigestIsPresent() {
        val digest = "sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        val body = sampleBody.replace("12345678}", """12345678, "digest":"$digest"}""")
        val info = GithubUpdateChecker.parseLatest(body, "0.2.0").update!!
        assertEquals(digest, info.digest)
        val file = java.io.File.createTempFile("update", ".apk")
        try {
            file.writeText("abc")
            assertTrue(GithubUpdateChecker.matchesDigest(file, info.digest))
            file.writeText("abd")
            assertFalse(GithubUpdateChecker.matchesDigest(file, info.digest))
            assertFalse(GithubUpdateChecker.matchesDigest(file, null))
            val missing = GithubUpdateChecker.download(info.copy(digest = null), file) { error("unexpected download") }
            assertFalse(missing.ok)
            assertTrue(missing.error.orEmpty().contains("SHA-256"))
        } finally { file.delete() }
    }

    @Test
    fun parseLatestFindsNewerReleaseAndAsset() {
        val out = GithubUpdateChecker.parseLatest(sampleBody, "0.2.0")
        assertNull(out.error)
        val info = out.update
        assertNotNull(info)
        assertEquals("0.3.0", info!!.version)
        assertEquals(
            "https://github.com/GT-l/FrameGuide/releases/download/v0.3.0/frameguide-release.apk",
            info.downloadUrl
        )
        assertEquals("https://api.github.com/repos/GT-l/FrameGuide/releases/assets/42", info.fallbackUrl)
        assertEquals(12345678L, info.sizeBytes)
        assertEquals("frameguide-release.apk", info.assetName)
        assertEquals("https://github.com/GT-l/FrameGuide/releases", info.pageUrl)
    }

    @Test
    fun parseLatestReturnsNoUpdateWhenSameOrOlder() {
        val same = GithubUpdateChecker.parseLatest(sampleBody, "0.3.0")
        assertNull(same.update)
        assertNull(same.error)
        val newer = GithubUpdateChecker.parseLatest(sampleBody, "0.3.1")
        assertNull(newer.update)
        assertNull(newer.error)
    }

    @Test
    fun parseLatestStripsPrereleaseSuffix() {
        val body = """{"tag_name":"v0.4.0-rc1","assets":[{"name":"frameguide-release.apk","id":7,"browser_download_url":"https://example.com/a.apk","size":1}]}"""
        val out = GithubUpdateChecker.parseLatest(body, "0.3.0")
        assertEquals("0.4.0", out.update?.version)
    }

    @Test
    fun parseLatestReportsMissingAssetOrTag() {
        val noAsset = """{"tag_name":"v0.3.0","assets":[{"name":"other.txt","id":1,"browser_download_url":"https://example.com/x","size":1}]}"""
        val out = GithubUpdateChecker.parseLatest(noAsset, "0.2.0")
        assertNull(out.update)
        assertTrue(out.error!!.contains("frameguide-release.apk"))
        val noTag = """{"tag_name":"","assets":[]}"""
        val bad = GithubUpdateChecker.parseLatest(noTag, "0.2.0")
        assertNull(bad.update)
        assertTrue(bad.error!!.contains("tag_name"))
    }

    @Test
    fun versionComparisonIsNumeric() {
        assertTrue(GithubUpdateChecker.isNewer("0.3.0", "0.2.9"))
        assertTrue(GithubUpdateChecker.isNewer("1.0.0", "0.9.9"))
        assertFalse(GithubUpdateChecker.isNewer("0.2.0", "0.2.0"))
        assertFalse(GithubUpdateChecker.isNewer("0.1.9", "0.2.0"))
        assertTrue(GithubUpdateChecker.isNewer("0.10.0", "0.9.0"))
    }

    @Test
    fun sizeFormattingIsHumanReadable() {
        assertEquals("1.0 MB", GithubUpdateChecker.formatSize(1024L * 1024L))
        assertEquals("1.0 KB", GithubUpdateChecker.formatSize(1024L))
        assertEquals("未知大小", GithubUpdateChecker.formatSize(0L))
    }

    @Test
    fun hintSuggestsProxyAllowlistForCdnErrors() {
        val forbidden = GithubUpdateChecker.hint(403, "release-assets.githubusercontent.com")
        assertTrue(forbidden.contains("githubusercontent.com"))
        assertTrue(forbidden.contains("TUN"))
        assertTrue(GithubUpdateChecker.hint(502, "release-assets.githubusercontent.com").contains("稍后重试"))
        assertEquals("", GithubUpdateChecker.hint(200, "api.github.com"))
    }

    @Test
    fun browserUrlPrefersDirectLinkThenFallback() {
        val info = UpdateInfo(
            version = "0.3.0",
            downloadUrl = "https://github.com/GT-l/FrameGuide/releases/download/v0.3.0/frameguide-release.apk",
            fallbackUrl = "https://api.github.com/repos/GT-l/FrameGuide/releases/assets/1",
            assetName = "frameguide-release.apk",
            sizeBytes = 1L,
            pageUrl = "https://github.com/GT-l/FrameGuide/releases"
        )
        assertEquals(info.downloadUrl, info.browserUrl)
        assertEquals(
            "https://api.github.com/repos/GT-l/FrameGuide/releases/assets/1",
            info.copy(downloadUrl = "").browserUrl
        )
    }

    @Test
    fun downloadOutcomeOkRequiresFileAndNoError() {
        assertFalse(DownloadOutcome(null, "HTTP 403 @ cdn").ok)
        assertTrue(DownloadOutcome(null, "HTTP 403 @ cdn").error!!.contains("HTTP 403"))
        assertNull(DownloadOutcome(null, null).error)
        assertFalse(DownloadOutcome(null, null).ok)
    }

    @Test
    fun speedFormattingPicksUnitByMagnitude() {
        assertEquals("", GithubUpdateChecker.formatSpeed(0L))
        assertEquals("900 B/s", GithubUpdateChecker.formatSpeed(900L))
        assertEquals("480 KB/s", GithubUpdateChecker.formatSpeed(491_520L))
        assertEquals("2.5 MB/s", GithubUpdateChecker.formatSpeed(2_621_440L))
    }

    @Test
    fun etaFormattingBucketsByDuration() {
        assertEquals("", GithubUpdateChecker.formatEta(0L))
        assertEquals("", GithubUpdateChecker.formatEta(1L))
        assertEquals("剩余 42 秒", GithubUpdateChecker.formatEta(42L))
        assertEquals("剩余 3 分 12 秒", GithubUpdateChecker.formatEta(192L))
        assertEquals("剩余 1 小时 2 分", GithubUpdateChecker.formatEta(3_720L))
    }

    @Test
    fun progressDetailShowsBytesSpeedAndEta() {
        val p = DownloadProgress(
            percent = 12,
            bytes = 11_000_000L,
            totalBytes = 92_578_651L,
            bytesPerSecond = 491_520L,
            etaSeconds = 166L
        )
        val text = p.detailText()
        assertTrue(text.startsWith("10.5 MB / 88.3 MB"))
        assertTrue(text.contains("480 KB/s"))
        assertTrue(text.contains("剩余 2 分 46 秒"))
        // 速率未知时不显示「0 B/s · 剩余 0 秒」这类噪声
        val unknown = p.copy(bytesPerSecond = 0L, etaSeconds = 0L).detailText()
        assertFalse(unknown.contains("B/s"))
        assertFalse(unknown.contains("剩余"))
    }

    @Test
    fun averageSpeedUsesElapsedTime() {
        val outcome = DownloadOutcome(file = null, error = "x", bytes = 92_578_651L, elapsedMs = 120_000L)
        assertEquals(771_488L, outcome.avgBytesPerSecond)
        assertEquals(0L, DownloadOutcome(null, null).avgBytesPerSecond)
    }

    @Test
    fun percentIsZeroToHundredNotPerMille() {
        val total = 1000L
        assertEquals(0, GithubUpdateChecker.percentOf(0L, total))
        assertEquals(10, GithubUpdateChecker.percentOf(100L, total))
        assertEquals(50, GithubUpdateChecker.percentOf(500L, total))
        assertEquals(99, GithubUpdateChecker.percentOf(999L, total))
        assertEquals(100, GithubUpdateChecker.percentOf(total, total))
        assertEquals(0, GithubUpdateChecker.percentOf(1024L, 0L))
        assertEquals(100, GithubUpdateChecker.percentOf(2000L, total))
        val apk = 92_578_651L
        assertEquals(10, GithubUpdateChecker.percentOf(apk / 10 + 1, apk))
        assertEquals(88, GithubUpdateChecker.percentOf(apk * 88 / 100 + 1, apk))
    }
}
