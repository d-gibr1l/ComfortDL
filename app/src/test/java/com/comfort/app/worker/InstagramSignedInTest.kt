package com.comfort.app.worker

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** isInstagramSignedIn: an account's sessionid in the browser's cookies or the saved cookies.txt. */
class InstagramSignedInTest {
    @Test fun browserSession() {
        assertTrue(isInstagramSignedIn("csrftoken=abc; sessionid=123%3Axyz; ds_user_id=1", null))
        assertTrue(isInstagramSignedIn("sessionid=123", null))
    }

    @Test fun browserWithoutSession() {
        assertFalse(isInstagramSignedIn("csrftoken=abc; mid=x", null))
        assertFalse(isInstagramSignedIn("my_sessionid=1", null))
        assertFalse(isInstagramSignedIn("sessionid=; mid=x", null))
    }

    @Test fun savedCookies() {
        val signedIn = ".instagram.com\tTRUE\t/\tTRUE\t1999999999\tsessionid\t123%3Axyz\n"
        assertTrue(isInstagramSignedIn("", "# Netscape HTTP Cookie File\n$signedIn"))
        assertFalse(isInstagramSignedIn("", ".instagram.com\tTRUE\t/\tTRUE\t1999999999\tcsrftoken\tabc\n"))
        assertFalse(isInstagramSignedIn("", ".example.com\tTRUE\t/\tTRUE\t1999999999\tsessionid\tabc\n"))
    }
}
