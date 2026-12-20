package dev.myvault.core.storage

import java.io.File
import java.io.IOException

/** Programmable [SpaceProbe]; records allocations. */
class FakeSpaceProbe(
    var free: Long = Long.MAX_VALUE / 2,
    var allocatable: Long = Long.MAX_VALUE / 2,
    var allocateFails: Boolean = false,
    var queryFails: Boolean = false,
) : SpaceProbe {
    val allocations = mutableListOf<Long>()

    override fun freeBytes(): Long {
        if (queryFails) throw IOException("volume")
        return free
    }

    override fun allocatableBytes(): Long {
        if (queryFails) throw IOException("volume")
        return allocatable
    }

    override fun allocate(bytes: Long) {
        allocations += bytes
        if (allocateFails) throw IOException("allocate")
    }
}

/** Stand-in for the errno classifier: the JVM has no `android.system.ErrnoException`. */
class FakeOutOfSpace : IOException("ENOSPC (No space left on device)")

val FakeClassifier = StorageErrorClassifier { error -> error is FakeOutOfSpace || error.cause is FakeOutOfSpace }

/** Every regular file under [root], relative paths. */
fun File.relativeFiles(): List<String> =
    walkTopDown()
        .filter { it.isFile }
        .map { it.relativeTo(this).invariantSeparatorsPath }
        .sorted()
        .toList()
