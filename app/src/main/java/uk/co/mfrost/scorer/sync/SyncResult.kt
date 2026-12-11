package uk.co.mfrost.scorer.sync

/** Outcome of a sync pass, surfaced to the UI as a short status line. */
data class SyncResult(
    val uploaded: Int = 0,
    val downloaded: Int = 0,
    val deleted: Int = 0,
    /** Score ids whose local copy was replaced or removed this pass. */
    val changedIds: Set<String> = emptySet(),
    val error: String? = null,
)
