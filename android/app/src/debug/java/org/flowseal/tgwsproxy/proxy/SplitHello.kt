package org.flowseal.tgwsproxy.proxy

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketImpl
import javax.net.SocketFactory

/**
 * TG Flip change (not upstream): the address the Cloudflare relays are reached at. Cloudflare
 * answers any of its sites on any of its addresses, and the mobile filter (MTS, Dec 2026)
 * throttles some Cloudflare ranges (the relays' own 104.21/172.67 among them) but not others.
 * A big site's address (cdnjs, measured in the unthrottled range) is borrowed; the TLS name
 * stays the relay's, so the certificate is checked as usual. Null: use the relay's own address.
 */
object CfAddress {
    private const val BORROW_FROM = "cdnjs.cloudflare.com"
    private const val KEEP_MS = 10 * 60_000L
    @Volatile private var cached: InetAddress? = null
    @Volatile private var at = 0L

    fun get(): InetAddress? {
        val now = System.currentTimeMillis()
        cached?.takeIf { now - at < KEEP_MS }?.let { return it }
        return try {
            InetAddress.getAllByName(BORROW_FROM).firstOrNull { it.address.size == 4 }?.also {
                if (cached?.hostAddress != it.hostAddress) ProxyLog.i("CF relays via ${it.hostAddress}")
                cached = it
                at = now
            }
        } catch (_: Exception) {
            cached
        }
    }

    /** For RawWebSocket.connect's host. */
    fun hostFor(domain: String): String = get()?.hostAddress ?: domain
}

/**
 * TG Flip change (not upstream): cuts the TLS ClientHello into two TLS records, the cut inside
 * the server name (SNI). Some mobile networks (MTS, Russia, Dec 2026) drop connections by the
 * SNI in the first record and don't join records back together; servers must accept a
 * handshake split over records (TLS 1.2/1.3 allow it). Only the first record is touched,
 * everything after it passes unchanged.
 *
 * Used as the plain socket under an SSLSocket. It has no SocketImpl of its own, so Conscrypt
 * finds no file descriptor and uses its engine socket, which reads and writes through
 * [getInputStream]/[getOutputStream] (where the cut happens).
 */
class SplitHelloSocket(private val inner: Socket = Socket()) : Socket(null as SocketImpl?) {

    override fun connect(endpoint: SocketAddress) = inner.connect(endpoint)
    override fun connect(endpoint: SocketAddress, timeout: Int) = inner.connect(endpoint, timeout)
    override fun bind(bindpoint: SocketAddress?) = inner.bind(bindpoint)
    override fun getInetAddress(): InetAddress? = inner.inetAddress
    override fun getLocalAddress(): InetAddress? = inner.localAddress
    override fun getPort(): Int = inner.port
    override fun getLocalPort(): Int = inner.localPort
    override fun getRemoteSocketAddress(): SocketAddress? = inner.remoteSocketAddress
    override fun getLocalSocketAddress(): SocketAddress? = inner.localSocketAddress
    override fun getInputStream(): InputStream = inner.getInputStream()

    private val splitter by lazy { SplitOutput(inner.getOutputStream()) }
    override fun getOutputStream(): OutputStream = splitter

    override fun setTcpNoDelay(on: Boolean) { inner.tcpNoDelay = on }
    override fun getTcpNoDelay(): Boolean = inner.tcpNoDelay
    override fun setSoLinger(on: Boolean, linger: Int) = inner.setSoLinger(on, linger)
    override fun getSoLinger(): Int = inner.soLinger
    override fun setSoTimeout(timeout: Int) { inner.soTimeout = timeout }
    override fun getSoTimeout(): Int = inner.soTimeout
    override fun setSendBufferSize(size: Int) { inner.sendBufferSize = size }
    override fun getSendBufferSize(): Int = inner.sendBufferSize
    override fun setReceiveBufferSize(size: Int) { inner.receiveBufferSize = size }
    override fun getReceiveBufferSize(): Int = inner.receiveBufferSize
    override fun setKeepAlive(on: Boolean) { inner.keepAlive = on }
    override fun getKeepAlive(): Boolean = inner.keepAlive
    override fun setTrafficClass(tc: Int) { inner.trafficClass = tc }
    override fun getTrafficClass(): Int = inner.trafficClass
    override fun setReuseAddress(on: Boolean) { inner.reuseAddress = on }
    override fun getReuseAddress(): Boolean = inner.reuseAddress
    override fun close() = inner.close()
    override fun shutdownInput() = inner.shutdownInput()
    override fun shutdownOutput() = inner.shutdownOutput()
    override fun isConnected(): Boolean = inner.isConnected
    override fun isBound(): Boolean = inner.isBound
    override fun isClosed(): Boolean = inner.isClosed
    override fun isInputShutdown(): Boolean = inner.isInputShutdown
    override fun isOutputShutdown(): Boolean = inner.isOutputShutdown
    override fun toString(): String = "SplitHello($inner)"

    /** Holds bytes until the first TLS record is complete, sends it as two, then passes through. */
    private class SplitOutput(private val out: OutputStream) : OutputStream() {
        private var done = false
        private val head = ByteArrayOutputStream()

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        @Synchronized
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (done) { out.write(b, off, len); return }
            head.write(b, off, len)
            val buf = head.toByteArray()
            if (buf.isNotEmpty() && buf[0] != HANDSHAKE) { finish(buf, null); return }
            if (buf.size < 5) return
            val recLen = ((buf[3].toInt() and 0xff) shl 8) or (buf[4].toInt() and 0xff)
            if (buf.size < 5 + recLen) return
            finish(buf, recLen)
        }

        private fun finish(buf: ByteArray, recLen: Int?) {
            done = true
            if (recLen == null || recLen < 8) { out.write(buf); out.flush(); return }
            val payload = buf.copyOfRange(5, 5 + recLen)
            val cut = cutPoint(payload)
            val first = record(buf, payload, 0, cut)
            val second = record(buf, payload, cut, payload.size)
            // The first packet ends a few bytes into the second record: a filter that finds both
            // records whole in one packet joins them (tested: then the hello is still dropped).
            val inPacket = minOf(PACKET_INTO_SECOND, second.size)
            out.write(first + second.copyOfRange(0, inPacket))
            out.flush()
            try { Thread.sleep(PACKET_PAUSE_MS) } catch (_: InterruptedException) {}
            out.write(second, inPacket, second.size - inPacket)
            if (buf.size > 5 + recLen) out.write(buf, 5 + recLen, buf.size - 5 - recLen)
            out.flush()
            if (!logged) {
                logged = true
                ProxyLog.i("TLS hello split into two records (cut at $cut of ${payload.size})")
            }
        }

        private fun record(hdr: ByteArray, p: ByteArray, from: Int, to: Int): ByteArray {
            val n = to - from
            val r = ByteArray(5 + n)
            r[0] = hdr[0]; r[1] = hdr[1]; r[2] = hdr[2]
            r[3] = (n shr 8).toByte(); r[4] = n.toByte()
            System.arraycopy(p, from, r, 5, n)
            return r
        }

        override fun flush() = synchronized(this) { if (done) out.flush() }
        override fun close() = out.close()
    }

    companion object {
        private const val HANDSHAKE: Byte = 0x16
        /** Bytes of the second record (its 5-byte header included) sent in the first packet. */
        private const val PACKET_INTO_SECOND = 10
        /** Pause between the two packets, so they really leave as two. */
        private const val PACKET_PAUSE_MS = 50L
        @Volatile private var logged = false

        /** Two bytes into the SNI host name, or the middle when there is none. */
        fun cutPoint(payload: ByteArray): Int {
            // ClientHello: type(1) len(3) version(2) random(32) session_id; then search the
            // server_name extension (type 0) for its host name.
            var i = 4 + 2 + 32
            if (payload.size <= i) return payload.size / 2
            i += 1 + (payload[i].toInt() and 0xff)                         // session id
            if (payload.size < i + 2) return payload.size / 2
            i += 2 + u16(payload, i)                                       // cipher suites
            if (payload.size < i + 1) return payload.size / 2
            i += 1 + (payload[i].toInt() and 0xff)                         // compression
            if (payload.size < i + 2) return payload.size / 2
            val end = minOf(payload.size, i + 2 + u16(payload, i))
            i += 2
            while (i + 4 <= end) {
                val type = u16(payload, i)
                val len = u16(payload, i + 2)
                if (type == 0 && len >= 5) {
                    // list len(2) name type(1) name len(2) name
                    val nameAt = i + 4 + 5
                    if (nameAt + 2 < end) return nameAt + 2
                }
                i += 4 + len
            }
            return payload.size / 2
        }

        private fun u16(b: ByteArray, i: Int) = ((b[i].toInt() and 0xff) shl 8) or (b[i + 1].toInt() and 0xff)

        /** For OkHttp: plain sockets that split the hello of the TLS made over them. */
        val factory: SocketFactory = object : SocketFactory() {
            override fun createSocket(): Socket = SplitHelloSocket()
            override fun createSocket(host: String, port: Int): Socket =
                SplitHelloSocket(Socket(host, port))
            override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
                SplitHelloSocket(Socket(host, port, localHost, localPort))
            override fun createSocket(host: InetAddress, port: Int): Socket =
                SplitHelloSocket(Socket(host, port))
            override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
                SplitHelloSocket(Socket(address, port, localAddress, localPort))
        }
    }
}
