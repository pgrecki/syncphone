package pl.syncphone.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.cert.X509Certificate
import javax.net.ssl.SSLSocket

val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false }

@Serializable
data class Entry(val p: String, val h: String, val s: Long, val m: Long)

@Serializable
data class BaseChange(val p: String, val h: String? = null)

@Serializable
data class Run(val bytes: Long, val total: Long, val files: Int, val of: Int)

@Serializable
data class Msg(
    val t: String,
    val err: String? = null,
    val name: String? = null,
    val kind: Kind? = null,
    val port: Int = 0,
    val folder: String? = null,
    val path: String? = null,
    val hash: String? = null,
    val expect: String? = null,
    val keep: Boolean = false,
    val size: Long = 0,
    val offset: Long = 0,
    val mtime: Long = 0,
    val mode: Mode? = null,
    val token: String? = null,
    val text: String? = null,
    val mine: Boolean = false,
    val count: Int = 0,
    val entries: List<Entry>? = null,
    val bases: List<BaseChange>? = null,
    val suggestions: List<Suggestion>? = null,
    val offer: Offer? = null,
    val names: List<String>? = null,
    val notes: List<ConflictNote>? = null,
    val title: String? = null,
    /** Napisy na przyciskach powiadomienia z komputera. */
    val acts: List<String>? = null,
    val battery: Int? = null,
    val manual: Boolean = false,
    val note: NoteKind? = null,
    val rules: Rules? = null,
    /** Wersja reguł; -1 oznacza program, który ich nie zna. */
    val rev: Long = -1,
    /** Telefon: która wersja aplikacji na nim działa. */
    val app: AppVersion? = null,
    /** Komputer: wersja, którą może dać telefonowi. */
    val apk: AppVersion? = null,
    /** Telefon: kontakty pasujące do pytania. */
    val people: List<Person>? = null,
    /** Telefon: czy dzwonek jest wyciszony. */
    val quiet: Boolean? = null,
    /** Ile z całego przebiegu już za nami; bez tego druga strona widziałaby tylko pojedyncze pliki. */
    val run: Run? = null,
    /** Długość surowych bajtów po nagłówku. */
    val body: Long = 0,
)

/** Jedno połączenie: ramki [długość][json], po których mogą iść surowe bajty. */
class Conn(private val socket: SSLSocket) : Closeable {
    private val input = DataInputStream(BufferedInputStream(socket.inputStream, 1 shl 16))
    private val output = DataOutputStream(BufferedOutputStream(socket.outputStream, 1 shl 16))
    val peerId = Identity.idOf(socket.session.peerCertificates[0] as X509Certificate)
    val address: InetAddress = socket.inetAddress
    /** Dopóki nie wiemy, kto to, przyjmujemy tylko małe wiadomości. */
    var limit = 64 * 1024

    var timeout: Int
        get() = socket.soTimeout
        set(v) { socket.soTimeout = v }

    fun send(m: Msg) { write(m); output.flush() }

    private fun write(m: Msg) {
        val b = json.encodeToString(Msg.serializer(), m).toByteArray()
        output.writeInt(b.size); output.write(b)
    }

    fun send(m: Msg, body: InputStream, onBytes: (Int) -> Unit = {}) {
        write(m)
        val buf = ByteArray(1 shl 16); var left = m.body
        while (left > 0) {
            val n = body.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (n < 0) throw IOException("Plik skrócił się podczas wysyłania")
            output.write(buf, 0, n); left -= n; onBytes(n)
        }
        output.flush()
    }

    fun receive(): Msg {
        val n = input.readInt()
        if (n < 0 || n > limit) throw IOException("Nieprawidłowa ramka")
        val b = ByteArray(n); input.readFully(b)
        return try { json.decodeFromString(Msg.serializer(), String(b)) } catch (e: IllegalArgumentException) { throw IOException("Nieprawidłowa wiadomość", e) }
    }

    fun body(length: Long, sink: (ByteArray, Int) -> Unit) {
        val buf = ByteArray(1 shl 16); var left = length
        while (left > 0) {
            val n = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (n < 0) throw IOException("Przerwane połączenie")
            sink(buf, n); left -= n
        }
    }

    // ---- obraz i dźwięk ----
    fun frame(kind: Int, flags: Int, time: Long, data: ByteArray) {
        output.writeByte(kind); output.writeByte(flags); output.writeLong(time); output.writeInt(data.size); output.write(data)
    }
    fun flush() = output.flush()
    fun nextFrame(): LiveFrame {
        val k = input.readUnsignedByte(); val f = input.readUnsignedByte(); val t = input.readLong(); val n = input.readInt()
        if (n < 0 || n > MAX_FRAME) throw IOException("Nieprawidłowa klatka")
        return LiveFrame(k, f, t, ByteArray(n).also(input::readFully))
    }

    /** Wysyła prośbę i czeka na odpowiedź; „wait” oznacza, że druga strona jeszcze pracuje. */
    fun ask(m: Msg): Msg { send(m); return reply() }

    fun reply(): Msg {
        while (true) {
            val r = receive()
            if (r.t == "wait") continue
            if (r.t == "err") throw Refused(r.err ?: "błąd")
            return r
        }
    }

    override fun close() { try { socket.close() } catch (_: IOException) {} }

    companion object {
        private const val MAX_FRAME = 16 * 1024 * 1024
        fun open(identity: Identity, host: String, port: Int, timeoutMs: Int = 4000): Conn {
            val address = InetAddress.getByName(host)
            if (!isHome(address)) throw IOException("Adres spoza sieci domowej")
            val plain = java.net.Socket()
            try {
                plain.connect(InetSocketAddress(address, port), timeoutMs)
                plain.tcpNoDelay = true
                val s = identity.ssl.socketFactory.createSocket(plain, host, port, true) as SSLSocket
                s.useClientMode = true
                s.enabledProtocols = arrayOf("TLSv1.3")
                s.soTimeout = 15_000
                s.startHandshake()
                s.soTimeout = 60_000
                return Conn(s)
            } catch (e: Throwable) { plain.close(); throw e }
        }

        /** Tylko adresy prywatne: pierwsza wersja działa wyłącznie w sieci domowej. */
        fun isHome(a: InetAddress): Boolean {
            if (a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress) return true
            val b = a.address
            return b.size == 16 && (b[0].toInt() and 0xfe) == 0xfc
        }
    }
}

class Refused(val code: String) : IOException(code)
