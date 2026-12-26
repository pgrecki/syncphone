package pl.syncphone.core

/** Co zrobić z jednym plikiem. „Local” to strona, która prowadzi synchronizację. */
sealed interface Op {
    val path: String
    data class SetBase(override val path: String, val hash: String?) : Op
    data class Pull(override val path: String, val expectLocal: String?) : Op
    data class Push(override val path: String, val expectRemote: String?) : Op
    /** Obie strony mają różne wersje; ta druga zostaje obok jako kopia. */
    data class PullKeepingLocal(override val path: String, val expectLocal: String) : Op
    data class PushKeepingRemote(override val path: String, val expectRemote: String) : Op
    data class DeleteLocal(override val path: String, val expectLocal: String) : Op
    data class DeleteRemote(override val path: String, val expectRemote: String) : Op
}

/**
 * Porównanie trójstronne: stan u mnie, u drugiej strony i ostatni wspólny stan.
 * Brak wspólnego stanu nigdy nie prowadzi do usunięcia pliku.
 */
fun plan(mode: Mode, keepDeleted: Boolean, local: Map<String, Entry>, remote: Map<String, Entry>, base: Map<String, String>): List<Op> {
    val ops = ArrayList<Op>()
    for (p in (local.keys + remote.keys + base.keys).sorted()) {
        val l = local[p]?.h; val r = remote[p]?.h; val b = base[p]
        if (l == r) { if (b != l) ops += Op.SetBase(p, l); continue }
        when (mode) {
            Mode.BOTH -> ops += when {
                l == b -> if (r == null) Op.DeleteLocal(p, l!!) else Op.Pull(p, l)
                r == b -> if (l == null) Op.DeleteRemote(p, r!!) else Op.Push(p, r)
                l == null -> Op.Pull(p, null)
                r == null -> Op.Push(p, null)
                else -> if (local[p]!!.m >= remote[p]!!.m) Op.PushKeepingRemote(p, r) else Op.PullKeepingLocal(p, l)
            }
            Mode.SEND -> when {
                l == null -> if (b != null) ops += if (!keepDeleted && r == b) Op.DeleteRemote(p, r!!) else Op.SetBase(p, null)
                l == b -> {}
                r == null || r == b -> ops += Op.Push(p, r)
                else -> ops += Op.PushKeepingRemote(p, r)
            }
            Mode.RECEIVE -> when {
                r == null -> if (b != null) ops += if (!keepDeleted && l == b) Op.DeleteLocal(p, l!!) else Op.SetBase(p, null)
                r == b -> {}
                l == null || l == b -> ops += Op.Pull(p, l)
                else -> ops += Op.PullKeepingLocal(p, l)
            }
        }
    }
    return ops
}
