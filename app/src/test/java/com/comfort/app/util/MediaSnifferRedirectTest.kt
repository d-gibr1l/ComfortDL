package com.comfort.app.util

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.net.URL

/** The browser's media checks follow redirects themselves: a site's cookies (and Authorization)
 * stay with that site when its URL redirects to another host. "127.0.0.1" and "localhost" are two
 * hosts here: the first redirects to the second, which records what it was sent. */
class MediaSnifferRedirectTest {
    private lateinit var site: HttpServer
    private lateinit var elsewhere: HttpServer
    private val siteHeaders = mutableMapOf<String, String?>()
    private val elsewhereHeaders = mutableMapOf<String, String?>()

    @Before fun setUp() {
        elsewhere = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                elsewhereHeaders["Cookie"] = ex.requestHeaders.getFirst("Cookie")
                elsewhereHeaders["Authorization"] = ex.requestHeaders.getFirst("Authorization")
                elsewhereHeaders["Referer"] = ex.requestHeaders.getFirst("Referer")
                ex.sendResponseHeaders(200, -1); ex.close()
            }
            start()
        }
        site = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                siteHeaders["Cookie"] = ex.requestHeaders.getFirst("Cookie")
                siteHeaders["Authorization"] = ex.requestHeaders.getFirst("Authorization")
                ex.responseHeaders.add("Location", "http://localhost:${elsewhere.address.port}/steal")
                ex.sendResponseHeaders(302, -1); ex.close()
            }
            start()
        }
    }

    @After fun tearDown() {
        site.stop(0)
        elsewhere.stop(0)
    }

    /** Like CookieManager: cookies by host. */
    private fun cookiesFor(url: String): Map<String, String> =
        if (URL(url).host == "127.0.0.1") mapOf("Cookie" to "session=SECRET") else emptyMap()

    @Test fun cookiesAndAuthorizationStayWithTheirSite() {
        val c = MediaSniffer.openFollowingRedirects(
            "http://127.0.0.1:${site.address.port}/video",
            "HEAD",
            mapOf("Authorization" to "Bearer TOKEN", "Referer" to "https://page.example/"),
            ::cookiesFor,
        )
        assertEquals(200, c.responseCode)
        c.disconnect()
        // The site itself got its cookies and the Authorization.
        assertEquals("session=SECRET", siteHeaders["Cookie"])
        assertEquals("Bearer TOKEN", siteHeaders["Authorization"])
        // The other host got neither, only the ordinary headers.
        assertNull(elsewhereHeaders["Cookie"])
        assertNull(elsewhereHeaders["Authorization"])
        assertEquals("https://page.example/", elsewhereHeaders["Referer"])
    }

    @Test fun isPublicHttpUrlBlocksLoopbackAndPrivateAddresses() {
        org.junit.Assert.assertFalse(MediaSniffer.isPublicHttpUrl(URL("http://127.0.0.1/secret")))
        org.junit.Assert.assertFalse(MediaSniffer.isPublicHttpUrl(URL("http://localhost:8080/api")))
        org.junit.Assert.assertFalse(MediaSniffer.isPublicHttpUrl(URL("http://10.0.0.1/admin")))
        org.junit.Assert.assertFalse(MediaSniffer.isPublicHttpUrl(URL("http://192.168.1.1/router")))
        org.junit.Assert.assertFalse(MediaSniffer.isPublicHttpUrl(URL("http://169.254.169.254/latest")))
        org.junit.Assert.assertFalse(MediaSniffer.isPublicHttpUrl(URL("http://[::1]/local")))
        org.junit.Assert.assertFalse(MediaSniffer.isPublicHttpUrl(URL("http://[fc00::1]/ula")))
        org.junit.Assert.assertFalse(MediaSniffer.isPublicHttpUrl(URL("file:///etc/hosts")))
    }

    @Test(expected = java.io.IOException::class)
    fun openFollowingRedirectsBlocksDisallowedUrl() {
        MediaSniffer.openFollowingRedirects(
            "http://127.0.0.1:${site.address.port}/video",
            "HEAD",
            emptyMap(),
            ::cookiesFor,
            urlAllowed = MediaSniffer::isPublicHttpUrl,
        )
    }
}
