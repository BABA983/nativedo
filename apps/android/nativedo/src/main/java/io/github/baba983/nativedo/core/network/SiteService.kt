package io.github.baba983.nativedo.core.network

import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString.Companion.toByteString
import org.xbill.DNS.DClass
import org.xbill.DNS.Flags
import org.xbill.DNS.HTTPSRecord
import org.xbill.DNS.Message
import org.xbill.DNS.Name
import org.xbill.DNS.Rcode
import org.xbill.DNS.Record
import org.xbill.DNS.SVCBBase
import org.xbill.DNS.Section
import org.xbill.DNS.Type

/** One provider, one public HTTPS RR. Share its address hints and ECH key across concurrent dials. */
internal class SiteService(private val client: OkHttpClient, endpoint: HttpUrl) {
    data class Answer(val addresses: List<InetAddress>, val ech: ByteArray?)

    private val name = Name.fromString(DohSettings.queryName("linux.do") + ".")
    private val question = Record.newRecord(name, Type.HTTPS, DClass.IN)
    private val query = Message.newQuery(question).apply { header.id = 0 }.toWire()
    private val request = Request.Builder().header("Accept", "application/dns-message")
        .url(endpoint.newBuilder().addQueryParameter("dns", query.toByteString().base64Url().trimEnd('=')).build())
        .build()
    private var answer: Answer? = null
    private var expires: Long? = null

    @Synchronized fun lookup(): Answer? {
        if (expires?.let { it - System.nanoTime() > 0 } == true) return answer
        answer = null
        expires = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        val record = try {
            client.newCall(request).execute().use { response ->
                val body = response.body ?: return null
                if (!response.isSuccessful || body.contentType()?.subtype != "dns-message") return null
                if (body.source().request(65536)) return null
                val msg = Message(body.bytes())
                if (msg.header.id != 0 || !msg.header.getFlag(Flags.QR.toInt()) || msg.header.getFlag(Flags.TC.toInt()) ||
                    msg.rcode != Rcode.NOERROR || msg.question != question) return null
                msg.getSection(Section.ANSWER).filterIsInstance<HTTPSRecord>()
                    .filter { it.name == name && it.dClass == DClass.IN && it.svcPriority > 0 &&
                        it.targetName == Name.root && it.getSvcParamValue(SVCBBase.MANDATORY) == null }
                    .minByOrNull { it.svcPriority }
            }
        } catch (_: IOException) {
            null
        } ?: return null
        val v4 = record.getSvcParamValue(SVCBBase.IPV4HINT) as? SVCBBase.ParameterIpv4Hint
        val v6 = record.getSvcParamValue(SVCBBase.IPV6HINT) as? SVCBBase.ParameterIpv6Hint
        val hints = v4?.addresses.orEmpty() + v6?.addresses.orEmpty()
        answer = Answer(hints.filter(CfRanges::isCloudflare), record.getSvcParamValue(SVCBBase.ECH)?.toWire())
        expires = System.nanoTime() + TimeUnit.SECONDS.toNanos(record.ttl.coerceAtMost(300))
        return answer
    }
}
