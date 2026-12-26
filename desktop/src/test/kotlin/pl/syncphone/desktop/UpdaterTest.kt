package pl.syncphone.desktop

import java.io.File
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.Signature
import kotlin.test.*

class UpdaterTest {
    private val dir = Files.createTempDirectory("pobrane").toFile()
    private val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    @AfterTest fun clean() { dir.deleteRecursively() }

    private fun deb(name: String, version: String, sign: Boolean = true): File {
        val d = File(dir, "w-$version").apply { File(this, "DEBIAN").mkdirs() }
        File(d, "DEBIAN/control").writeText("Package: syncphone\nVersion: $version\nArchitecture: all\nMaintainer: x <x@localhost>\nDescription: x\n")
        val f = File(dir, name); check(ProcessBuilder("dpkg-deb", "--root-owner-group", "--build", d.path, f.path).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor() == 0); d.deleteRecursively()
        if (sign) { val s = Signature.getInstance("SHA256withRSA").apply { initSign(pair.private); update(f.readBytes()) }.sign()
            f.appendBytes("%-16s%-12s%-6s%-6s%-8s%-10s`\n".format("_syncphone/", "0", "0", "0", "100644", s.size.toString()).toByteArray() + s) }
        return f
    }

    @Test fun `wybiera najnowszy podpisany pakiet`() {
        assertNull(Updater.pick(dir, "2.4.0", pair.public))
        deb("syncphone_2.4.0_amd64.deb", "2.4.0"); assertNull(Updater.pick(dir, "2.4.0", pair.public))
        deb("syncphone_9.0.0_amd64.deb", "9.0.0", sign = false); assertNull(Updater.pick(dir, "2.4.0", pair.public))
        deb("syncphone_2.5.0_amd64.deb", "2.5.0"); val x = deb("syncphone_2.10.0_amd64 (1).deb", "2.10.0")
        assertEquals("2.10.0", Updater.pick(dir, "2.4.0", pair.public)?.version)
        assertEquals(0, ProcessBuilder("dpkg-deb", "-c", x.path).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor())
        // Jeden zmieniony bajt albo cudzy klucz unieważnia pakiet.
        x.writeBytes(x.readBytes().also { it[200] = (it[200] + 1).toByte() }); assertEquals("2.5.0", Updater.pick(dir, "2.4.0", pair.public)?.version)
        assertNull(Updater.pick(dir, "2.4.0", KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().public)); File(dir, "syncphone_1_amd64.deb").writeText("krótki"); assertNotNull(Updater.pick(dir, "2.4.0", pair.public))
    }

    @Test fun `porównuje numery`() { assertTrue(Updater.newer("2.10", "2.9.9")); assertFalse(Updater.newer("2.4.0", "2.4")); assertFalse(Updater.newer("x", "2.4")); assertFalse(Updater.newer("2.5", "rozwojowa")) }
}
