package uk.co.mfrost.scorer.core.edit

/**
 * Snapshot-based undo/redo. Because [uk.co.mfrost.scorer.core.model.Score] is
 * immutable and edits share unchanged structure, keeping whole snapshots is
 * cheap and can't drift out of sync the way recorded inverse operations can.
 */
class History<T>(initial: T, private val limit: Int = 200) {
    private val undoStack = ArrayDeque<T>()
    private val redoStack = ArrayDeque<T>()

    var current: T = initial
        private set

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun push(next: T) {
        if (next == current) return
        undoStack.addLast(current)
        if (undoStack.size > limit) undoStack.removeFirst()
        redoStack.clear()
        current = next
    }

    fun undo(): T? {
        val prev = undoStack.removeLastOrNull() ?: return null
        redoStack.addLast(current)
        current = prev
        return prev
    }

    fun redo(): T? {
        val next = redoStack.removeLastOrNull() ?: return null
        undoStack.addLast(current)
        current = next
        return next
    }

    /** Replaces the current state without recording it, e.g. after reloading a file synced from elsewhere. */
    fun reset(state: T) {
        undoStack.clear()
        redoStack.clear()
        current = state
    }
}
