package uk.co.mfrost.scorer.core.sync

/** One step of a sync pass. */
sealed interface SyncAction {
    val id: String

    /** Send the local copy up; [create] if there is no remote file yet. */
    data class Upload(override val id: String, val create: Boolean) : SyncAction
    data class Download(override val id: String) : SyncAction
    data class DeleteLocal(override val id: String) : SyncAction
    data class DeleteRemote(override val id: String) : SyncAction
}

/**
 * Decides what a two-way sync pass should do, independently of any cloud
 * API, so the rules can be unit-tested.
 *
 * Conflicts resolve last-write-wins by modification time. The [baseline]
 * (each score's timestamp at the last successful sync) is what lets a
 * deletion propagate: a score missing on one side that is unchanged since
 * the baseline on the other was deleted, not newly created.
 */
object SyncPlanner {

    fun plan(local: Map<String, Long>, remote: Map<String, Long>, baseline: Map<String, Long>): List<SyncAction> =
        (local.keys + remote.keys).sorted().mapNotNull { id ->
            val l = local[id]
            val r = remote[id]
            val base = baseline[id]
            when {
                l != null && r != null -> when {
                    l > r -> SyncAction.Upload(id, create = false)
                    r > l -> SyncAction.Download(id)
                    else -> null
                }
                l != null -> if (base != null && l <= base) SyncAction.DeleteLocal(id) else SyncAction.Upload(id, create = true)
                r != null -> if (base != null && r <= base) SyncAction.DeleteRemote(id) else SyncAction.Download(id)
                else -> null
            }
        }

    /** The baseline to record after [actions] all succeeded. */
    fun nextBaseline(local: Map<String, Long>, remote: Map<String, Long>, actions: List<SyncAction>): Map<String, Long> {
        val deleted = actions.filter { it is SyncAction.DeleteLocal || it is SyncAction.DeleteRemote }.map { it.id }.toSet()
        return (local.keys + remote.keys).filter { it !in deleted }.associateWith { id ->
            maxOf(local[id] ?: Long.MIN_VALUE, remote[id] ?: Long.MIN_VALUE)
        }
    }
}
