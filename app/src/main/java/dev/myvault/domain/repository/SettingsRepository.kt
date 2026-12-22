package dev.myvault.domain.repository

import dev.myvault.domain.model.AppPreferences
import dev.myvault.domain.model.AutoLockTimeout
import dev.myvault.domain.model.SortOrder

/** Preferences of the unlocked vault (ADR 0019, D2). */
interface SettingsRepository {
    /** Stored values; a missing or unknown entry falls back to [AppPreferences.DEFAULT]. */
    suspend fun load(): AppPreferences

    suspend fun setAutoLock(timeout: AutoLockTimeout)

    suspend fun setGalleryOrder(order: SortOrder)
}
