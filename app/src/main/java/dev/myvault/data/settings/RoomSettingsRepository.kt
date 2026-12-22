package dev.myvault.data.settings

import dev.myvault.core.database.VaultDatabase
import dev.myvault.core.database.dao.AppSettingDao
import dev.myvault.core.database.entity.AppSettingEntity
import dev.myvault.domain.model.AppPreferences
import dev.myvault.domain.model.AutoLockTimeout
import dev.myvault.domain.model.SortOrder
import dev.myvault.domain.repository.SettingsRepository

/**
 * `app_settings` rows (schema v3, ADR 0019 D2). Keys and values are explicit,
 * stable codes: renaming a Kotlin constant never changes what is stored.
 */
class RoomSettingsRepository(
    private val dao: AppSettingDao,
) : SettingsRepository {
    constructor(database: VaultDatabase) : this(database.appSettingDao())

    override suspend fun load(): AppPreferences {
        val stored = dao.all().associate { it.key to it.value }
        return AppPreferences(
            autoLock = stored[KEY_AUTO_LOCK]?.let(SettingCodes::autoLockOf) ?: AppPreferences.DEFAULT.autoLock,
            galleryOrder = stored[KEY_GALLERY_ORDER]?.let(SettingCodes::orderOf) ?: AppPreferences.DEFAULT.galleryOrder,
        )
    }

    override suspend fun setAutoLock(timeout: AutoLockTimeout) =
        dao.put(AppSettingEntity(KEY_AUTO_LOCK, SettingCodes.codeOf(timeout)))

    override suspend fun setGalleryOrder(order: SortOrder) =
        dao.put(AppSettingEntity(KEY_GALLERY_ORDER, SettingCodes.codeOf(order)))

    companion object {
        const val KEY_AUTO_LOCK = "auto_lock"
        const val KEY_GALLERY_ORDER = "gallery_order"
    }
}

/** Persisted codes. Never change an existing entry. */
object SettingCodes {
    private val AUTO_LOCK =
        mapOf(
            AutoLockTimeout.IMMEDIATE to "IMMEDIATE",
            AutoLockTimeout.SECONDS_30 to "30S",
            AutoLockTimeout.MINUTE_1 to "1M",
            AutoLockTimeout.MINUTES_5 to "5M",
        )
    private val ORDER =
        mapOf(
            SortOrder.NEWEST_FIRST to "NEWEST_FIRST",
            SortOrder.OLDEST_FIRST to "OLDEST_FIRST",
        )

    fun codeOf(timeout: AutoLockTimeout): String = AUTO_LOCK.getValue(timeout)

    fun codeOf(order: SortOrder): String = ORDER.getValue(order)

    fun autoLockOf(code: String): AutoLockTimeout? = AUTO_LOCK.entries.firstOrNull { it.value == code }?.key

    fun orderOf(code: String): SortOrder? = ORDER.entries.firstOrNull { it.value == code }?.key
}
