package io.github.baba983.nativedo.core.network

import java.net.Inet4Address
import java.net.InetAddress
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import org.xbill.DNS.DClass
import org.xbill.DNS.Flags
import org.xbill.DNS.HTTPSRecord
import org.xbill.DNS.Message
import org.xbill.DNS.Name
import org.xbill.DNS.Record
import org.xbill.DNS.SVCBBase
import org.xbill.DNS.Section
import org.xbill.DNS.Type

class SiteServiceTest {
    // A malformed answer or a different owner must never supply the TLS configuration.
    @Test fun serviceRecordsAreBoundToTheirOwnerAndResolver() {
        val name = Name.fromString("cloudflare-ech.com.")
        val address = InetAddress.getByName("104.18.10.118") as Inet4Address
        fun reply(owner: Name, key: Byte): MockResponse {
            val msg = Message(0)
            msg.header.setFlag(Flags.QR.toInt())
            msg.addRecord(Record.newRecord(name, Type.HTTPS, DClass.IN), Section.QUESTION)
            msg.addRecord(HTTPSRecord(owner, DClass.IN, 60, 1, Name.root, listOf(
                SVCBBase.ParameterIpv4Hint(listOf(address)), SVCBBase.ParameterEch(byteArrayOf(0, 1, key)),
            )), Section.ANSWER)
            return MockResponse().setBody(Buffer().write(msg.toWire())).setHeader("Content-Type", "application/dns-message")
        }
        MockWebServer().use { server ->
            server.enqueue(reply(name, 7))
            server.enqueue(reply(Name.fromString("other.example."), 8))
            server.enqueue(MockResponse().setBody("broken").setHeader("Content-Type", "application/dns-message"))
            server.enqueue(reply(name, 9))
            val client = OkHttpClient()
            fun resolver(path: String) = SiteService(client, server.url(path))
            val first = resolver("/a")
            assertEquals(listOf(address), first.lookup()!!.addresses)
            assertNull(resolver("/b").lookup())
            assertNull(resolver("/c").lookup())
            assertArrayEquals(byteArrayOf(0, 1, 9), resolver("/d").lookup()!!.ech)
            assertArrayEquals(byteArrayOf(0, 1, 7), first.lookup()!!.ech)
            assertEquals(4, server.requestCount)
        }
    }
}
