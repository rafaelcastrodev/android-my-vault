package dev.myvault.core.storage

import android.system.ErrnoException
import android.system.OsConstants
import java.io.IOException

/** Tells whether a file-system failure means the volume is full (D2). */
fun interface StorageErrorClassifier {
    fun isOutOfSpace(error: IOException): Boolean
}

/**
 * Android classifier: libcore reports write failures as an [IOException]
 * whose cause chain holds the [ErrnoException]; `ENOSPC` (no space) and
 * `EDQUOT` (quota) both mean the write cannot continue for lack of space.
 */
object ErrnoStorageErrorClassifier : StorageErrorClassifier {
    override fun isOutOfSpace(error: IOException): Boolean {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < MAX_DEPTH) {
            if (current is ErrnoException &&
                (current.errno == OsConstants.ENOSPC || current.errno == OsConstants.EDQUOT)
            ) {
                return true
            }
            current = current.cause
            depth++
        }
        return false
    }

    private const val MAX_DEPTH = 8
}
