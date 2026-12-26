package pl.syncphone.core

import kotlin.test.*

class PlanTest {
    private fun e(p: String, h: String?, m: Long = 0) = if (h == null) emptyMap() else mapOf(p to Entry(p, h, 1, m))
    private fun one(mode: Mode, keep: Boolean, l: String?, r: String?, b: String?, lm: Long = 1, rm: Long = 2) =
        plan(mode, keep, e("f", l, lm), e("f", r, rm), if (b == null) emptyMap() else mapOf("f" to b)).singleOrNull()

    @Test fun `obie strony`() {
        assertEquals(Op.Push("f", null), one(Mode.BOTH, true, "a", null, null))
        assertEquals(Op.Pull("f", null), one(Mode.BOTH, true, null, "a", null))
        assertEquals(Op.DeleteLocal("f", "a"), one(Mode.BOTH, true, "a", null, "a"))
        assertEquals(Op.DeleteRemote("f", "a"), one(Mode.BOTH, true, null, "a", "a"))
        assertEquals(Op.Push("f", null), one(Mode.BOTH, true, "b", null, "a"), "zmiana wygrywa z usunięciem")
        assertEquals(Op.PullKeepingLocal("f", "a"), one(Mode.BOTH, true, "a", "b", null))
        assertEquals(Op.PushKeepingRemote("f", "b"), one(Mode.BOTH, true, "a", "b", "c", 5, 2))
        assertNull(one(Mode.BOTH, true, "a", "a", "a"))
    }

    @Test fun `bez wspolnego stanu nic nie jest usuwane ani nadpisywane`() {
        val v = listOf(null, "a", "b")
        for (mode in Mode.entries) for (keep in listOf(true, false)) for (l in v) for (r in v) {
            val op = one(mode, keep, l, r, null)
            assertFalse(op is Op.DeleteLocal || op is Op.DeleteRemote, "$mode $l $r $op")
            assertFalse(op is Op.Pull && l != null || op is Op.Push && r != null, "$mode $l $r $op")
        }
    }

    @Test fun `jednokierunkowy nigdy nie zmienia nadawcy`() {
        val v = listOf(null, "a", "b", "c")
        for (keep in listOf(true, false)) for (l in v) for (r in v) for (b in v) {
            val s = one(Mode.SEND, keep, l, r, b)
            assertFalse(s is Op.Pull || s is Op.PullKeepingLocal || s is Op.DeleteLocal)
            val q = one(Mode.RECEIVE, keep, l, r, b)
            assertFalse(q is Op.Push || q is Op.PushKeepingRemote || q is Op.DeleteRemote)
            if (keep) assertFalse(s is Op.DeleteRemote || q is Op.DeleteLocal)
        }
    }

    @Test fun `kierunki sa lustrzane`() {
        val v = listOf(null, "a", "b", "c")
        fun flip(o: Op?): Op? = when (o) {
            is Op.Pull -> Op.Push(o.path, o.expectLocal); is Op.PullKeepingLocal -> Op.PushKeepingRemote(o.path, o.expectLocal)
            is Op.DeleteLocal -> Op.DeleteRemote(o.path, o.expectLocal); else -> o
        }
        for (keep in listOf(true, false)) for (l in v) for (r in v) for (b in v)
            assertEquals(one(Mode.SEND, keep, l, r, b), flip(one(Mode.RECEIVE, keep, r, l, b)), "$l $r $b")
    }
}
