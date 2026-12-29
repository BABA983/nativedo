package io.github.baba983.nativedo.core.session

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

internal class CookieOwnershipTest {
    @Test
    fun lookalikeHostsCannotReachTheBrowserJar() {
        var accesses = 0
        val jar = SharedCookieJar("https://linux.do/") { accesses++; error("unexpected jar access") }
        assertTrue(jar.isSessionHost("https://www.linux.do/"))
        for (host in listOf("notlinux.do", "linux.do.example.com", "linux.do@example.com")) {
            val url = "https://$host/".toHttpUrl()
            assertEquals("", jar.requestCookieHeader(url))
            assertFalse(jar.saveSetCookie(url, "_t=other; Path=/"))
        }
        assertEquals(0, accesses)
    }

    @Test
    fun rotationsFollowTheClaimedReaderOnly() {
        val jar = SharedCookieJar("https://linux.do/")
        jar.rotated("first", "second")
        jar.claimForReader("first")
        assertTrue(jar.isReaders("second"))
        jar.rotated("other", "unconfirmed")
        assertFalse(jar.isReaders("unconfirmed"))
        jar.claimForReader("other")
        assertFalse(jar.isReaders("second"))
        assertTrue(jar.isReaders("unconfirmed"))
    }
}
