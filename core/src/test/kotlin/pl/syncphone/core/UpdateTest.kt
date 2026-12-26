package pl.syncphone.core

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.*

class UpdateTest {
    private val tmp = Files.createTempDirectory("wersje").toFile()
    private inner class D(val name: String, override val kind: Kind, val has: AppVersion?) : Env {
        val home = File(tmp, "$name/home").apply { mkdirs() }; val log = CopyOnWriteArrayList<String>()
        @Volatile var running = has; @Volatile var carried = 9; @Volatile var may = true
        override val defaultName = name; override val app get() = running
        override fun defaultRoot() = File(home, "SyncPhone"); override fun downloads() = home; override fun allowedRoots() = listOf(home); override fun suggestions() = emptyList<Suggestion>()
        override fun notify(title: String, text: String) { log += "$title: $text" }
        override fun phoneApp(full: Boolean) = if (kind == Kind.PHONE) null else AppVersion(carried, "3.$carried", full) to File(home, "$full.apk").apply { if (!exists()) writeBytes(ByteArray(3_000_000) { (it * (if (full) 7 else 3)).toByte() }) }
        override fun mayInstall() = may
        override fun install(apk: File, version: AppVersion) { log += "instaluję ${version.name} ${version.full} ${apk.length()} ${apk.readBytes()[1]}"; running = version }
        override fun updateReady(peer: Peer, version: AppVersion) { log += "czeka ${version.name}" }
        val node = Node(File(tmp, "$name/data"), this, 0, false, 200, 100).also { it.start() }
    }
    private val pc = D("pc", Kind.COMPUTER, null); private val tel = D("tel", Kind.PHONE, AppVersion(8, "2.4.0", true))
    private fun join(folder: String? = null) { tel.node.joinByCode((folder?.let { pc.node.invite(it) } ?: pc.node.invite()).replace(Regex("&a=[^&]*"), "&a=127.0.0.1")); until("para") { pc.node.peer(tel.node.id) != null && tel.node.peer(pc.node.id) != null } }
    @AfterTest fun clean() { pc.node.close(); tel.node.close(); Thread.sleep(50); tmp.deleteRecursively() }

    @Test fun `laptop aktualizuje telefon`() {
        join(); until("laptop wie") { pc.node.flow.value.updates[tel.node.id]?.code == 9 }; until("telefon wie") { tel.node.flow.value.updates[pc.node.id]?.code == 9 }
        Thread.sleep(600); assertEquals(1, tel.log.count { it == "czeka 3.9" })
        tel.may = false; pc.node.offerUpdate(tel.node.id); Thread.sleep(500); assertTrue(tel.log.none { it.startsWith("instaluję") })
        tel.may = true; pc.node.offerUpdate(tel.node.id); until("instalacja") { "instaluję 3.9 true 3000000 7" in tel.log }
        until("koniec") { pc.node.flow.value.updates.isEmpty() && tel.node.flow.value.updates.isEmpty() && "tel: SyncPhone jest już w wersji 3.9" in pc.log }
        assertEquals(1f, tel.node.flow.value.updating); tel.node.updateOver(); assertNull(tel.node.flow.value.updating)
        pc.carried = 7; assertFailsWith<SyncException> { tel.node.update(pc.node.id) }; assertEquals(1, tel.log.count { it.startsWith("instaluję") })
    }

    @Test fun `obca osoba nie da nowej wersji`() {
        val f = pc.node.addFolder("wspólny", File(pc.home, "w").apply { mkdirs() }, emptyMap()); join(f)
        assertFalse(tel.node.peer(pc.node.id)!!.mine); Thread.sleep(700)
        assertTrue(pc.node.flow.value.updates.isEmpty() && tel.node.flow.value.updates.isEmpty()); assertFailsWith<SyncException> { tel.node.update(pc.node.id) }; assertTrue(tel.log.none { it.startsWith("instaluję") })
    }
}
