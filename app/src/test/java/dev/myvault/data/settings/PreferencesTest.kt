package dev.myvault.data.settings

import dev.myvault.core.database.dao.AppSettingDao
import dev.myvault.core.database.entity.AppSettingEntity
import dev.myvault.domain.model.AppPreferences
import dev.myvault.domain.model.AutoLockTimeout
import dev.myvault.domain.model.SortOrder
import dev.myvault.feature.gallery.GalleryOrderStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** `app_settings` codes, the in-memory preferences and the persisted gallery order (ADR 0019, D2). */
@OptIn(ExperimentalCoroutinesApi::class)
class PreferencesTest {
    private class FakeDao : AppSettingDao {
        val rows = linkedMapOf<String, String>()
        var failWrites = false
        var failReads = false

        override suspend fun all(): List<AppSettingEntity> {
            if (failReads) throw IOException("read")
            return rows.map { AppSettingEntity(it.key, it.value) }
        }

        override suspend fun put(setting: AppSettingEntity) {
            if (failWrites) throw IOException("write")
            rows[setting.key] = setting.value
        }
    }

    private val dao = FakeDao()
    private val repository = RoomSettingsRepository(dao)
    private var unlocked = true
    private val loaded = mutableListOf<AppPreferences>()

    private fun TestScope.preferences() =
        VaultPreferences(
            repositoryOf = { if (unlocked) repository else null },
            scope = backgroundScope,
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            onLoaded = { loaded += it },
        )

    @Test
    fun emptyTableMeansDefaults() =
        runTest {
            assertEquals(AppPreferences.DEFAULT, repository.load())
            assertEquals(AutoLockTimeout.IMMEDIATE, AppPreferences.DEFAULT.autoLock)
            assertEquals(SortOrder.NEWEST_FIRST, AppPreferences.DEFAULT.galleryOrder)
        }

    @Test
    fun valuesAreStoredAsStableCodes() =
        runTest {
            repository.setAutoLock(AutoLockTimeout.MINUTES_5)
            repository.setGalleryOrder(SortOrder.OLDEST_FIRST)
            assertEquals(mapOf("auto_lock" to "5M", "gallery_order" to "OLDEST_FIRST"), dao.rows)
            assertEquals(AppPreferences(AutoLockTimeout.MINUTES_5, SortOrder.OLDEST_FIRST), repository.load())
            mapOf(
                AutoLockTimeout.IMMEDIATE to "IMMEDIATE",
                AutoLockTimeout.SECONDS_30 to "30S",
                AutoLockTimeout.MINUTE_1 to "1M",
                AutoLockTimeout.MINUTES_5 to "5M",
            ).forEach { (timeout, code) ->
                assertEquals(code, SettingCodes.codeOf(timeout))
                assertEquals(timeout, SettingCodes.autoLockOf(code))
            }
        }

    @Test
    fun unknownCodesAndKeysFallBackToDefaults() =
        runTest {
            dao.rows["auto_lock"] = "10M"
            dao.rows["gallery_order"] = "RANDOM"
            dao.rows["future_key"] = "x"
            assertEquals(AppPreferences.DEFAULT, repository.load())
        }

    @Test
    fun loadPublishesTheStoredValues() =
        runTest {
            dao.rows["auto_lock"] = "30S"
            dao.rows["gallery_order"] = "OLDEST_FIRST"
            val preferences = preferences()
            assertEquals(AutoLockTimeout.IMMEDIATE, preferences.autoLock.value)
            preferences.load(repository)
            assertEquals(AutoLockTimeout.SECONDS_30, preferences.autoLock.value)
            assertEquals(listOf(AppPreferences(AutoLockTimeout.SECONDS_30, SortOrder.OLDEST_FIRST)), loaded)
        }

    @Test
    fun failedLoadKeepsWhatIsInMemory() =
        runTest {
            val preferences = preferences()
            preferences.setAutoLock(AutoLockTimeout.MINUTE_1)
            dao.failReads = true
            preferences.load(repository)
            assertEquals(AutoLockTimeout.MINUTE_1, preferences.autoLock.value)
            assertTrue(loaded.isEmpty())
        }

    @Test
    fun settingTheTimeoutUpdatesMemoryAndTheTable() =
        runTest {
            val preferences = preferences()
            assertTrue(preferences.setAutoLock(AutoLockTimeout.MINUTES_5))
            assertEquals(AutoLockTimeout.MINUTES_5, preferences.autoLock.value)
            assertEquals("5M", dao.rows["auto_lock"])
        }

    @Test
    fun failedWriteRevertsMemory() =
        runTest {
            val preferences = preferences()
            dao.failWrites = true
            assertFalse(preferences.setAutoLock(AutoLockTimeout.MINUTES_5))
            assertEquals(AutoLockTimeout.IMMEDIATE, preferences.autoLock.value)
        }

    @Test
    fun lockedWriteIsRefused() =
        runTest {
            val preferences = preferences()
            unlocked = false
            assertFalse(preferences.setAutoLock(AutoLockTimeout.SECONDS_30))
            assertEquals(AutoLockTimeout.IMMEDIATE, preferences.autoLock.value)
            assertTrue(dao.rows.isEmpty())
        }

    @Test
    fun galleryOrderTogglePersistsAndRestoreDoesNot() =
        runTest {
            val preferences = preferences()
            val store = GalleryOrderStore(persist = preferences::persistGalleryOrder)
            store.toggle()
            runCurrent()
            assertEquals(SortOrder.OLDEST_FIRST, store.order.value)
            assertEquals("OLDEST_FIRST", dao.rows["gallery_order"])
            dao.rows.clear()
            store.restore(SortOrder.NEWEST_FIRST)
            assertEquals(SortOrder.NEWEST_FIRST, store.order.value)
            assertTrue(dao.rows.isEmpty())
        }
}
