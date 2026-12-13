package io.github.baba983.nativedo.core.network

import java.net.DatagramSocket
import java.net.Inet6Address
import java.net.InetAddress
import java.security.SecureRandom

/**
 * Cloudflare's published ranges and candidate sampling over them.
 *
 * The range tables are Cloudflare's own public lists (https://www.cloudflare.com/ips-v4 and
 * /ips-v6): public facts, embedded so the app can tell a Cloudflare answer from a poisoned one
 * and can sample addresses inside the ranges without asking anyone. Sampling logic mirrors the
 * empirically-verified shapes: IPv4 one host per /24 weighted by range size, skipping
 * 104.16.0.0/15 (Cloudflare's own hosting ranges, which answer no other zone); IPv6 only in
 * the shared-proxy pools that actually serve other zones.
 */
internal object CfRanges {

    private fun v4(a: Int, b: Int, c: Int, d: Int): UInt =
        (a.toUInt() shl 24) or (b.toUInt() shl 16) or (c.toUInt() shl 8) or d.toUInt()

    private val v4Ranges: List<Pair<UInt, Int>> = listOf(
        v4(173, 245, 48, 0) to 20,
        v4(103, 21, 244, 0) to 22,
        v4(103, 22, 200, 0) to 22,
        v4(103, 31, 4, 0) to 22,
        v4(141, 101, 64, 0) to 18,
        v4(108, 162, 192, 0) to 18,
        v4(190, 93, 240, 0) to 20,
        v4(188, 114, 96, 0) to 20,
        v4(197, 234, 240, 0) to 22,
        v4(198, 41, 128, 0) to 17,
        v4(162, 158, 0, 0) to 15,
        v4(104, 16, 0, 0) to 13,
        v4(104, 24, 0, 0) to 14,
        v4(172, 64, 0, 0) to 13,
        v4(131, 0, 72, 0) to 22,
    )

    private val skipV4 = v4(104, 16, 0, 0) to 15

    private fun bytesOf(vararg hextets: Int): ByteArray {
        val bytes = ByteArray(16)
        hextets.forEachIndexed { index, hextet ->
            bytes[index * 2] = (hextet shr 8).toByte()
            bytes[index * 2 + 1] = hextet.toByte()
        }
        return bytes
    }

    private val v6Ranges: List<Pair<ByteArray, Int>> = listOf(
        bytesOf(0x2400, 0xcb00, 0, 0, 0, 0, 0, 0) to 32,
        bytesOf(0x2606, 0x4700, 0, 0, 0, 0, 0, 0) to 32,
        bytesOf(0x2803, 0xf800, 0, 0, 0, 0, 0, 0) to 32,
        bytesOf(0x2405, 0xb500, 0, 0, 0, 0, 0, 0) to 32,
        bytesOf(0x2405, 0x8100, 0, 0, 0, 0, 0, 0) to 32,
        bytesOf(0x2a06, 0x98c0, 0, 0, 0, 0, 0, 0) to 29,
        bytesOf(0x2c0f, 0xf248, 0, 0, 0, 0, 0, 0) to 32,
    )

    fun isCloudflare(address: InetAddress): Boolean = when (address) {
        is Inet6Address -> isCloudflareV6(address.address)
        else -> {
            val value = address.address.fold(0u) { acc, byte -> (acc shl 8) or byte.toUByte().toUInt() }
            v4Ranges.any { (network, prefix) -> value and mask(prefix) == network }
        }
    }

    private fun isCloudflareV6(bytes: ByteArray): Boolean =
        v6Ranges.any { (network, prefix) -> matchesPrefix(bytes, network, prefix) }

    /** The anti-poisoning rule: a usable answer is non-empty and every address is Cloudflare's. */
    fun allCloudflare(addresses: List<InetAddress>): Boolean =
        addresses.isNotEmpty() && addresses.all { isCloudflare(it) }

    /**
     * [count] random IPv4 near the shared pools: one host per /24, ranges weighted by how many
     * /24s they hold, Cloudflare's own hosting range skipped.
     */
    fun sampleV4(count: Int, random: SecureRandom = SecureRandom()): List<InetAddress> {
        val weights = v4Ranges.map { (_, prefix) -> 1L shl (24 - prefix) }
        val total = weights.sum()
        val seenSubnets = mutableSetOf<UInt>()
        val out = mutableListOf<InetAddress>()
        var attempts = 0
        while (out.size < count && attempts < count * 16) {
            attempts++
            var pick = randomBelow(random, total)
            var index = 0
            while (pick >= weights[index]) {
                pick -= weights[index]
                index++
            }
            val (network, _) = v4Ranges[index]
            val subnet = network or (pick.toUInt() shl 8)
            if (!seenSubnets.add(subnet)) {
                continue
            }
            val host = 1u + randomBelow(random, 254).toUInt()
            val value = subnet or host
            if (value and mask(skipV4.second) == skipV4.first) {
                continue
            }
            out += InetAddress.getByAddress(
                byteArrayOf(
                    (value shr 24).toByte(), (value shr 16).toByte(),
                    (value shr 8).toByte(), value.toByte(),
                ),
            )
        }
        return out
    }

    /**
     * [count] random IPv6 in the pools empirical testing showed serving other zones: the
     * 2606:4700:3030::/48 - 3037::/48 proxies and the 2606:4700::6812-681f shared range.
     */
    fun sampleV6(count: Int, random: SecureRandom = SecureRandom()): List<InetAddress> {
        val out = mutableListOf<InetAddress>()
        var attempts = 0
        while (out.size < count && attempts < count * 16) {
            attempts++
            val bytes = ByteArray(4).also { random.nextBytes(it) }
            val third = bytes[0].toInt() and 0xff
            val low = (((bytes[2].toInt() and 0xff) shl 8) or (bytes[3].toInt() and 0xff)).coerceAtLeast(1)
            val hextets = IntArray(8)
            hextets[0] = 0x2606
            hextets[1] = 0x4700
            if (third % 3 == 0) {
                hextets[6] = 0x6812 + (bytes[1].toInt() and 0xff) % 14
            } else {
                hextets[2] = 0x3030 + (bytes[1].toInt() and 0xff) % 8
                hextets[6] = if (third and 1 == 0) 0x6815 else 0xac43
            }
            hextets[7] = low
            val address = InetAddress.getByAddress(bytesOf(*hextets))
            if (address !in out) {
                out += address
            }
        }
        return out
    }

    /** Whether this device has a v4/v6 route at all; a UDP connect consults the routing table and sends nothing. */
    fun localFamilySupport(): Pair<Boolean, Boolean> {
        fun routed(address: InetAddress): Boolean = runCatching {
            DatagramSocket().use { socket ->
                socket.connect(address, 443)
                socket.isConnected
            }
        }.getOrDefault(false)
        return routed(InetAddress.getByName("1.1.1.1")) to
            routed(InetAddress.getByName("2606:4700:4700::1111"))
    }

    private fun mask(prefix: Int): UInt =
        if (prefix == 0) 0u else UInt.MAX_VALUE shl (32 - prefix)

    private fun matchesPrefix(bytes: ByteArray, network: ByteArray, prefix: Int): Boolean {
        val fullBytes = prefix / 8
        val remainingBits = prefix % 8
        for (index in 0 until fullBytes) {
            if (bytes[index] != network[index]) {
                return false
            }
        }
        if (remainingBits == 0) {
            return true
        }
        val maskByte = (0xff shl (8 - remainingBits))
        return (bytes[fullBytes].toInt() and maskByte) == (network[fullBytes].toInt() and maskByte)
    }

    private fun randomBelow(random: SecureRandom, bound: Long): Long {
        val bytes = ByteArray(8)
        random.nextBytes(bytes)
        val value = bytes.fold(0L) { acc, byte -> (acc shl 8) or (byte.toLong() and 0xff) } and Long.MAX_VALUE
        return value % bound
    }
}
