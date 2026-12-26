package pl.syncphone.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

val random = SecureRandom()
fun randomHex(bytes: Int) = ByteArray(bytes).also(random::nextBytes).hex()
fun ByteArray.hex(): String {
    val out = CharArray(size * 2)
    for (i in indices) { val v = this[i].toInt() and 0xff; out[i * 2] = "0123456789abcdef"[v ushr 4]; out[i * 2 + 1] = "0123456789abcdef"[v and 15] }
    return String(out)
}
fun sha256(): MessageDigest = MessageDigest.getInstance("SHA-256")

/** Klucz i certyfikat urządzenia. Identyfikator urządzenia to skrót certyfikatu. */
class Identity(private val key: PrivateKey, private val cert: X509Certificate, provider: java.security.Provider? = null) {
    val id = idOf(cert)

    /** Certyfikaty są samopodpisane; o zaufaniu decyduje [Node] po identyfikatorze, zaraz po uzgodnieniu TLS. */
    val ssl: SSLContext = (if (provider != null) SSLContext.getInstance("TLS", provider) else SSLContext.getInstance("TLS")).apply {
        init(arrayOf(Keys()), arrayOf(AnyValidSelfSigned), random)
    }

    private inner class Keys : X509ExtendedKeyManager() {
        override fun getClientAliases(t: String?, i: Array<out java.security.Principal>?) = arrayOf("d")
        override fun getServerAliases(t: String?, i: Array<out java.security.Principal>?) = arrayOf("d")
        override fun chooseClientAlias(t: Array<out String>?, i: Array<out java.security.Principal>?, s: Socket?) = "d"
        override fun chooseServerAlias(t: String?, i: Array<out java.security.Principal>?, s: Socket?) = if (t?.startsWith("EC") == true) "d" else null
        override fun chooseEngineClientAlias(t: Array<out String>?, i: Array<out java.security.Principal>?, e: SSLEngine?) = "d"
        override fun chooseEngineServerAlias(t: String?, i: Array<out java.security.Principal>?, e: SSLEngine?) = if (t?.startsWith("EC") == true) "d" else null
        override fun getCertificateChain(a: String?) = arrayOf(cert)
        override fun getPrivateKey(a: String?) = key
    }

    companion object {
        fun idOf(cert: X509Certificate) = sha256().digest(cert.encoded).hex()

        fun loadOrCreate(dir: File, provider: java.security.Provider? = null): Identity {
            val k = File(dir, "device.key"); val c = File(dir, "device.crt")
            if (k.exists() && c.exists()) return Identity(
                KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(k.readBytes())), parse(c.readBytes()), provider)
            dir.mkdirs()
            val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), random) }.generateKeyPair()
            val der = selfSigned(pair.private, pair.public.encoded)
            c.writeBytes(der)
            k.createNewFile(); k.setReadable(false, false); k.setReadable(true, true); k.setWritable(false, false); k.setWritable(true, true)
            k.writeBytes(pair.private.encoded)
            return Identity(pair.private, parse(der), provider)
        }

        private fun parse(der: ByteArray) =
            CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate

        private fun selfSigned(key: PrivateKey, spki: ByteArray): ByteArray {
            val algo = tlv(0x30, oid(1, 2, 840, 10045, 4, 3, 2))
            val name = tlv(0x30, tlv(0x31, tlv(0x30, oid(2, 5, 4, 3) + tlv(0x0c, "SyncPhone".toByteArray()))))
            val serial = tlv(0x02, BigInteger(127, random).add(BigInteger.ONE).toByteArray())
            val validity = tlv(0x30, tlv(0x17, "200101000000Z".toByteArray()) + tlv(0x18, "21200101000000Z".toByteArray()))
            val tbs = tlv(0x30, tlv(0xa0, tlv(0x02, byteArrayOf(2))) + serial + algo + name + validity + name + spki)
            val sig = Signature.getInstance("SHA256withECDSA").apply { initSign(key, random); update(tbs) }.sign()
            return tlv(0x30, tbs + algo + tlv(0x03, byteArrayOf(0) + sig))
        }

        private fun tlv(tag: Int, body: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(tag)
            when {
                body.size < 128 -> out.write(body.size)
                body.size < 256 -> { out.write(0x81); out.write(body.size) }
                else -> { out.write(0x82); out.write(body.size shr 8); out.write(body.size and 255) }
            }
            out.write(body); return out.toByteArray()
        }

        private fun oid(vararg n: Int): ByteArray {
            val out = ByteArrayOutputStream(); out.write(n[0] * 40 + n[1])
            for (v in n.drop(2)) {
                val parts = generateSequence(v) { if (it >= 128) it shr 7 else null }.map { it and 127 }.toList().reversed()
                parts.forEachIndexed { i, p -> out.write(if (i < parts.size - 1) p or 128 else p) }
            }
            return tlv(0x06, out.toByteArray())
        }
    }
}

private object AnyValidSelfSigned : X509TrustManager {
    private fun check(chain: Array<out X509Certificate>?) {
        val c = chain?.singleOrNull() ?: throw CertificateException("Oczekiwano jednego certyfikatu")
        try { c.verify(c.publicKey) } catch (e: Exception) { throw CertificateException(e) }
    }
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, t: String?) = check(chain)
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, t: String?) = check(chain)
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}
