package pl.syncphone.core

import kotlinx.serialization.Serializable
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import kotlin.concurrent.thread

const val DEFAULT_PORT = 47321

@Serializable
private data class Hello(val m: String, val id: String, val port: Int, val name: String? = null, val kind: Kind? = null)

/**
 * Szukanie urządzeń w sieci domowej. Pakiety niczego nie autoryzują: podają tylko adres,
 * a tożsamość i tak potwierdza potem certyfikat.
 */
class Discovery(
    private val id: String,
    private val port: () -> Int,
    /** Nazwa jest widoczna tylko wtedy, gdy otwarty jest ekran łączenia. */
    private val visibleAs: () -> Pair<String, Kind>?,
    private val found: (id: String, host: String, port: Int, name: String?, kind: Kind?) -> Unit,
) : Closeable {
    private val socket: DatagramSocket = DatagramSocket(null).apply {
        broadcast = true
        reuseAddress = true
        try { bind(InetSocketAddress(DEFAULT_PORT)) } catch (_: Exception) { bind(InetSocketAddress(0)) }
    }

    init {
        thread(isDaemon = true, name = "discovery") {
            val buf = ByteArray(2048)
            while (!socket.isClosed) {
                try {
                    val p = DatagramPacket(buf, buf.size); socket.receive(p)
                    if (!Conn.isHome(p.address)) continue
                    val h = json.decodeFromString(Hello.serializer(), String(p.data, 0, p.length))
                    if (h.id == id || !h.id.matches(Regex("[0-9a-f]{64}")) || h.port !in 1..65535) continue
                    found(h.id, p.address.hostAddress!!, h.port, h.name?.take(60), h.kind)
                    if (h.m == "who") send("here", p.socketAddress as InetSocketAddress)
                } catch (_: Exception) { if (!socket.isClosed) Thread.sleep(20) }
            }
        }
    }

    private fun send(what: String, to: InetSocketAddress) {
        val v = visibleAs()
        val b = json.encodeToString(Hello.serializer(), Hello(what, id, port(), v?.first, v?.second)).toByteArray()
        try { socket.send(DatagramPacket(b, b.size, to)) } catch (_: Exception) {}
    }

    fun who() {
        val targets = HashSet<InetAddress>()
        try {
            for (n in NetworkInterface.getNetworkInterfaces()) {
                if (!n.isUp || n.isLoopback) continue
                n.interfaceAddresses.mapNotNullTo(targets) { it.broadcast }
            }
        } catch (_: Exception) {}
        for (t in targets) send("who", InetSocketAddress(t, DEFAULT_PORT))
    }

    override fun close() = socket.close()

    companion object {
        /** Adresy do kodu QR; interfejsy wirtualne (docker, mosty) na końcu. */
        fun addresses(): List<String> = try {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
                .sortedBy { n -> if (Regex("^(docker|br-|veth|virbr|vmnet|tun|tap|wg|rmnet|ccmni)").containsMatchIn(n.name)) 1 else 0 }
                .flatMap { it.inetAddresses.toList() }
                .filter { it is Inet4Address && Conn.isHome(it) }.map { it.hostAddress!! }.take(5)
        } catch (_: Exception) { emptyList() }
    }
}
