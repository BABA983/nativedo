package io.github.baba983.nativedo.core.network

import android.net.http.X509TrustManagerExtensions
import androidx.annotation.Keep
import java.net.InetAddress
import java.net.Socket
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager
import org.conscrypt.Conscrypt
import org.conscrypt.ConscryptNetworkSecurityPolicy
import org.conscrypt.DomainEncryptionMode

/** Only layered site sockets with an HTTPS RR key use the ECH provider. */
internal class SiteTls(
    private val platform: SSLSocketFactory,
    trust: X509TrustManager,
    private val dns: DoHDns,
) : SSLSocketFactory() {
    private val encrypted by lazy {
        SSLContext.getInstance("TLS", Conscrypt.newProvider()).apply {
            init(null, arrayOf(SiteTrust(trust)), null)
        }.socketFactory
    }

    override fun createSocket(socket: Socket, host: String, port: Int, autoClose: Boolean): Socket {
        val config = dns.echConfig(host) ?: return platform.createSocket(socket, host, port, autoClose)
        val tls = encrypted.createSocket(socket, host, port, autoClose) as SSLSocket
        Conscrypt.setEchConfigList(tls, config)
        return tls
    }

    override fun getDefaultCipherSuites() = platform.defaultCipherSuites
    override fun getSupportedCipherSuites() = platform.supportedCipherSuites
    override fun createSocket() = platform.createSocket()
    override fun createSocket(host: String, port: Int) = platform.createSocket(host, port)
    override fun createSocket(ip: InetAddress, port: Int) = platform.createSocket(ip, port)
    override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int) =
        platform.createSocket(host, port, local, localPort)
    override fun createSocket(ip: InetAddress, port: Int, local: InetAddress, localPort: Int) =
        platform.createSocket(ip, port, local, localPort)
}

// Unbundled Conscrypt 2.10 discovers both methods by name. Its default UNKNOWN policy
// ignores even an explicitly supplied key. Keep Android's host-aware chain validation.
@Keep
internal class SiteTrust(platform: X509TrustManager) : X509TrustManager by platform {
    private val extensions = X509TrustManagerExtensions(platform)
    private val policy = object : ConscryptNetworkSecurityPolicy() {
        override fun getDomainEncryptionMode(hostname: String?) = DomainEncryptionMode.REQUIRED
    }

    fun getNetworkSecurityPolicy(): ConscryptNetworkSecurityPolicy = policy

    fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, host: String) {
        extensions.checkServerTrusted(chain, authType, host)
    }
}
