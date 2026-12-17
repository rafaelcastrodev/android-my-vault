package dev.myvault.data.common

import java.time.Clock
import java.time.Instant
import java.util.UUID

/** Source of record identifiers (UUID v4 from a cryptographically strong RNG). */
fun interface IdGenerator {
    fun next(): String

    companion object {
        val RandomUuid = IdGenerator { UUID.randomUUID().toString() }
    }
}

/** Current time truncated to milliseconds, the precision stored in the database. */
internal fun Clock.nowMillis(): Instant = Instant.ofEpochMilli(millis())
