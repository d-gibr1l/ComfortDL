package com.comfort.app.util

import com.comfort.app.ShareActivity
import com.comfort.app.data.BackupRestore
import com.comfort.app.data.GalleryDlPreferences
import com.comfort.app.data.mergeNetscapeCookies
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityHardeningTest {

    @Test
    fun backupRestore_blocksUnsafeSettingsAndUris() {
        assertTrue(BackupRestore.isUnsafeRestoreSetting(GalleryDlPreferences.KEY_EXTRA_ARGS))
        assertTrue(BackupRestore.isUnsafeRestoreSetting(GalleryDlPreferences.KEY_EXTRA_ARGS_YT_DLP))
        assertTrue(BackupRestore.isUnsafeRestoreSetting(GalleryDlPreferences.KEY_EXTRA_ARGS_GALLERY_DL))
        assertTrue(BackupRestore.isUnsafeRestoreSetting(GalleryDlPreferences.KEY_PROXY_URL))
        assertTrue(BackupRestore.isUnsafeRestoreSetting(GalleryDlPreferences.KEY_PROXY_ENABLED))
        assertTrue(BackupRestore.isUnsafeRestoreSetting(GalleryDlPreferences.KEY_NO_CHECK_CERTIFICATES))
        assertTrue(BackupRestore.isUnsafeRestoreSetting(GalleryDlPreferences.KEY_CUSTOM_HEADERS))
        assertFalse(BackupRestore.isUnsafeRestoreSetting(GalleryDlPreferences.KEY_VIDEO_QUALITY))

        assertTrue(BackupRestore.isUnsafeRestoredUri("file:///data/user/0/com.comfort.app/files/private/a.jpg"))
        assertTrue(BackupRestore.isUnsafeRestoredUri("content://com.comfort.app.fileprovider/private/a.jpg", "com.comfort.app"))
        assertFalse(BackupRestore.isUnsafeRestoredUri("content://media/external/images/media/42", "com.comfort.app"))

        assertTrue(BackupRestore.isSafeRestoredUrl("https://example.com/post/1"))
        assertTrue(BackupRestore.isSafeRestoredUrl("http://example.com/post/1"))
        assertFalse(BackupRestore.isSafeRestoredUrl("file:///etc/hosts"))
        assertFalse(BackupRestore.isSafeRestoredUrl("--config=/tmp/x"))
    }

    @Test
    fun shareActivity_blocksLocalhostLanAndNonHttpUrls() {
        assertTrue(ShareActivity.isSafeExternalShareUrl("https://x.com/user/status/123"))
        assertTrue(ShareActivity.isSafeExternalShareUrl("http://example.org/video"))
        assertTrue(ShareActivity.isSafeExternalShareUrl("instagram.com/reel/abc"))

        assertFalse(ShareActivity.isSafeExternalShareUrl("ftp://example.com/file"))
        assertFalse(ShareActivity.isSafeExternalShareUrl("rtsp://example.com/stream"))
        assertFalse(ShareActivity.isSafeExternalShareUrl("file:///data/local/tmp/a"))
        assertFalse(ShareActivity.isSafeExternalShareUrl("http://127.0.0.1:8080/admin"))
        assertFalse(ShareActivity.isSafeExternalShareUrl("http://localhost/secret"))
        assertFalse(ShareActivity.isSafeExternalShareUrl("http://192.168.1.1/"))
        assertFalse(ShareActivity.isSafeExternalShareUrl("http://10.0.0.5/"))
        assertFalse(ShareActivity.isSafeExternalShareUrl("http://172.16.0.1/"))
        assertFalse(ShareActivity.isSafeExternalShareUrl("http://169.254.169.254/latest"))
        assertFalse(ShareActivity.isSafeExternalShareUrl("http://[::1]/local"))
        assertFalse(ShareActivity.isSafeExternalShareUrl("http://[fc00::1]/ula"))
        assertFalse(ShareActivity.isSafeExternalShareUrl("http://printer.local/"))
    }

    @Test
    fun updaters_enforceHttpsAndAllowedHosts() {
        assertTrue(EngineUpdater.isAllowedUpdateUrl("https://pypi.org/pypi/yt-dlp/json"))
        assertTrue(EngineUpdater.isAllowedUpdateUrl("https://files.pythonhosted.org/packages/x.whl"))
        assertTrue(EngineUpdater.isAllowedUpdateUrl("https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest"))
        assertTrue(EngineUpdater.isAllowedUpdateUrl("https://codeberg.org/mikf/gallery-dl/archive/abc.zip"))
        assertFalse(EngineUpdater.isAllowedUpdateUrl("http://pypi.org/pypi/yt-dlp/json"))
        assertFalse(EngineUpdater.isAllowedUpdateUrl("https://evil.example.com/yt-dlp.whl"))

        assertTrue(AppUpdater.isAllowedReleaseUrl("https://github.com/d-gibr1l/ComfortDL/releases/download/v1.7.1/Comfort.apk"))
        assertTrue(AppUpdater.isAllowedReleaseUrl("https://objects.githubusercontent.com/github-production-release-asset/1"))
        assertFalse(AppUpdater.isAllowedReleaseUrl("http://github.com/d-gibr1l/ComfortDL/Comfort.apk"))
        assertFalse(AppUpdater.isAllowedReleaseUrl("https://evil.example.com/Comfort.apk"))

        assertTrue(EngineUpdater.parseFork("github.com/user/repo") != null)
        assertTrue(EngineUpdater.parseFork("github.com/../repo") == null)
        assertTrue(EngineUpdater.parseFork("github.com/user/..") == null)
    }

    @Test
    fun mergeNetscapeCookies_keepsHostPrefixedCookiesHostOnly() {
        val merged = mergeNetscapeCookies(
            existing = "",
            host = "accounts.example.com",
            cookieHeader = "__Host-session=abc; regular=xyz",
        )
        assertTrue(merged.contains("accounts.example.com\tFALSE\t/\tTRUE\t"))
        assertTrue(merged.contains(".example.com\tTRUE\t/\tTRUE\t"))
    }
}
