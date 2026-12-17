package dev.myvault.core.storage

/**
 * Registry of object names with a write in progress (ADR 0010, D3).
 *
 * A name is acquired before its temporary file is created and released by
 * the caller only after the database transaction that references it (or
 * after giving up). Orphan maintenance never deletes a protected name.
 *
 * A [Scan] closes the race between a maintenance pass and a write that
 * finishes during it: every name active when the scan begins, or acquired
 * while it runs, stays protected until the scan ends, even if released in
 * between. A name released before the scan began was released after its
 * transaction committed, so the scan's database queries already see it.
 *
 * Thread-safe.
 */
class ActiveObjectNames {
    private val guard = Any()
    private val active = HashSet<String>()
    private val scans = ArrayList<Scan>()

    /** @return `false` if [name] is already active. */
    fun acquire(name: String): Boolean =
        synchronized(guard) {
            if (!active.add(name)) return false
            scans.forEach { it.protected += name }
            true
        }

    fun release(name: String) {
        synchronized(guard) { active.remove(name) }
    }

    fun isActive(name: String): Boolean = synchronized(guard) { name in active }

    fun beginScan(): Scan =
        synchronized(guard) {
            Scan(HashSet(active)).also { scans += it }
        }

    inner class Scan internal constructor(
        internal val protected: MutableSet<String>,
    ) : AutoCloseable {
        /** `true` if [name] was active at any moment since the scan began. */
        fun isProtected(name: String): Boolean = synchronized(guard) { name in protected || name in active }

        override fun close() {
            synchronized(guard) { scans.remove(this) }
        }
    }
}
