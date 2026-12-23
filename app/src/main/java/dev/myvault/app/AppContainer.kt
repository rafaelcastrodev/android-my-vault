package dev.myvault.app

import android.app.ActivityManager
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.os.storage.StorageManager
import android.webkit.MimeTypeMap
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import dev.myvault.VaultApplication
import dev.myvault.core.database.VaultDatabaseFactory
import dev.myvault.core.database.VaultDatabaseHandle
import dev.myvault.core.database.VaultDatabaseOpener
import dev.myvault.core.security.AndroidBiometricAvailability
import dev.myvault.core.security.AndroidBootClock
import dev.myvault.core.security.BiometricSlotManager
import dev.myvault.core.security.BootClock
import dev.myvault.core.security.KeystoreBiometricKeyStore
import dev.myvault.core.security.KeystoreSlotKeyStore
import dev.myvault.core.security.PinAttemptLimiter
import dev.myvault.core.security.VaultKeyManager
import dev.myvault.core.session.AndroidScreenOffSignal
import dev.myvault.core.session.AutoLock
import dev.myvault.core.session.UnlockMaintenance
import dev.myvault.core.session.VaultAccess
import dev.myvault.core.session.VaultSession
import dev.myvault.core.storage.ActiveObjectNames
import dev.myvault.core.storage.ErrnoStorageErrorClassifier
import dev.myvault.core.storage.SpacePolicy
import dev.myvault.core.storage.StorageManagerSpaceProbe
import dev.myvault.core.storage.VaultObjectStore
import dev.myvault.core.storage.VaultStorageLayout
import dev.myvault.data.media.AndroidThumbnailGenerator
import dev.myvault.data.media.ContentMediaSource
import dev.myvault.data.media.ExportNaming
import dev.myvault.data.media.MediaDeleter
import dev.myvault.data.media.MediaExporter
import dev.myvault.data.media.MediaImporter
import dev.myvault.data.media.MediaStoreOriginalDeletion
import dev.myvault.data.media.MediaStoreSharedGallery
import dev.myvault.data.media.ObjectReconciler
import dev.myvault.data.media.RoomImportCatalog
import dev.myvault.data.media.RoomMediaRepository
import dev.myvault.data.media.RoomObjectReferences
import dev.myvault.data.media.SessionMediaLibrary
import dev.myvault.data.media.StoreMediaFiles
import dev.myvault.data.settings.RoomSettingsRepository
import dev.myvault.data.settings.VaultPreferences
import dev.myvault.data.settings.VaultStorageUsage
import dev.myvault.data.thumbnail.BitmapThumbnailDecoder
import dev.myvault.data.thumbnail.EncryptedThumbnailRenderer
import dev.myvault.data.thumbnail.ThumbnailLoader
import dev.myvault.data.thumbnail.ThumbnailRepair
import dev.myvault.data.thumbnail.VaultImageLoader
import dev.myvault.data.video.SessionVideoPlayer
import dev.myvault.data.viewer.BitmapPhotoDecoder
import dev.myvault.data.viewer.PhotoBudget
import dev.myvault.data.viewer.PhotoViewer
import dev.myvault.data.viewer.SessionPhotoViewer
import dev.myvault.feature.deletion.DeletionNotices
import dev.myvault.feature.gallery.GalleryOrderStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Application-scoped object graph (ADR 0009, D3), built by hand without a DI
 * framework. Lives as long as the process; [vaultAccess] and [session] are
 * the only holders of unlocked keys and of the open database.
 */
class AppContainer(
    context: Context,
    clock: BootClock? = null,
) {
    private val appContext = context.applicationContext

    /** Outlives screens: unlock bookkeeping and database closing finish even if the UI goes away. */
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val keyDirectory: File = VaultKeyManager.defaultKeyDirectory(appContext)

    private val biometricSlot = BiometricSlotManager(keyDirectory, KeystoreBiometricKeyStore())

    private val keyManager =
        VaultKeyManager(keyDirectory, KeystoreSlotKeyStore(), biometricSlot = biometricSlot)

    /** `elapsedRealtime` + boot count; replaceable by instrumented tests of the auto-lock deadline. */
    private val bootClock: BootClock = clock ?: AndroidBootClock(appContext.contentResolver)

    private val attempts = PinAttemptLimiter(File(keyDirectory, PinAttemptLimiter.FILE_NAME), bootClock)

    private val databaseOpener =
        VaultDatabaseOpener(appContext, VaultDatabaseFactory.defaultDatabaseFile(appContext))

    /**
     * Preferences are read while the session opens, before the gate shows the
     * vault (ADR 0019, D2): the auto-lock time and gallery order are in memory
     * by the first frame and the first `onStop`.
     */
    val session: VaultSession<VaultDatabaseHandle> =
        VaultSession(
            openDatabase = { keys ->
                val handle = databaseOpener.open(keys)
                try {
                    preferences.load(RoomSettingsRepository(handle.database))
                } catch (e: Throwable) {
                    withContext(NonCancellable + Dispatchers.IO) { handle.close() }
                    throw e
                }
                handle
            },
            closeScope = applicationScope,
        )

    /** Auto-lock time and gallery order (ADR 0019, D2); written through the unlocked database. */
    val preferences: VaultPreferences =
        VaultPreferences(
            repositoryOf = { session.databaseOrNull()?.let { RoomSettingsRepository(it.database) } },
            scope = applicationScope,
            onLoaded = { galleryOrder.restore(it.galleryOrder) },
        )

    val vaultAccess =
        VaultAccess(
            keyManager = keyManager,
            biometricSlot = biometricSlot,
            attempts = attempts,
            session = session,
            databaseExists = databaseOpener::databaseExists,
            biometricAvailability = AndroidBiometricAvailability(appContext),
            scope = applicationScope,
        )

    /** Grace period in the background, screen-off and return checks (ADR 0019, D1). */
    val autoLock =
        AutoLock(
            clock = bootClock,
            timeout = { preferences.autoLock.value },
            isUnlocked = { session.isUnlocked.value },
            lock = vaultAccess::lock,
            screenOff = AndroidScreenOffSignal(appContext),
            scope = applicationScope,
        )

    private val storageLayout = VaultStorageLayout.default(appContext)

    /** Counts and sizes for Settings > Armazenamento (ADR 0019), computed in IO. */
    val storageUsage =
        VaultStorageUsage(
            counts = {
                session
                    .databaseOrNull()
                    ?.database
                    ?.mediaItemDao()
                    ?.countByKind()
                    ?.associate { it.kind to it.count }
            },
            root = storageLayout.root,
        )

    /** Names with a write in progress; shared by the store and maintenance (ADR 0010, D3). */
    private val activeObjectNames = ActiveObjectNames()

    /** Encrypted object files (ADR 0010). */
    val objectStore =
        VaultObjectStore(
            layout = storageLayout,
            spacePolicy = SpacePolicy(StorageManagerSpaceProbe(appContext, storageLayout.root)),
            errors = ErrnoStorageErrorClassifier,
            activeNames = activeObjectNames,
        )

    /** Single-item import (ADR 0011) and deletion of its original (ADR 0012); cancelled by every lock. */
    val importer: MediaImporter<VaultDatabaseHandle, IntentSender> =
        MediaImporter(
            session = session,
            catalogOf = { RoomImportCatalog(it.database) },
            store = objectStore,
            source = ContentMediaSource(appContext.contentResolver),
            thumbnails = AndroidThumbnailGenerator(appContext.contentResolver),
            deletion = MediaStoreOriginalDeletion(appContext),
            scope = applicationScope,
        )

    /** Thumbnails rebuilt from the encrypted content when missing or broken (ADR 0013, D6/D7). */
    private val thumbnailRepair =
        ThumbnailRepair(
            session = session,
            mediaOf = { RoomMediaRepository(it.database) },
            store = objectStore,
            renderer = EncryptedThumbnailRenderer(appContext.getSystemService(StorageManager::class.java)),
        )

    /** The only image loader (ADR 0013): passed to the screens that show thumbnails. */
    val images =
        VaultImageLoader(
            context = appContext,
            session = session,
            loader = ThumbnailLoader(session, objectStore, thumbnailRepair, BitmapThumbnailDecoder),
            scope = applicationScope,
        )

    /** The media table of the unlocked session, for the gallery pager (ADR 0014, D1/D4). */
    val mediaLibrary = SessionMediaLibrary(session)

    /** Gallery order (ADR 0014, D5), restored at each unlock and persisted since M14 (ADR 0019, D2). */
    val galleryOrder = GalleryOrderStore(persist = { preferences.persistGalleryOrder(it) })

    /** Full photos have their own owner and serialized decoder; never enter the thumbnail cache. */
    val photos: PhotoViewer<Bitmap> =
        SessionPhotoViewer(
            session,
            { RoomMediaRepository(it.database) },
            objectStore,
            BitmapPhotoDecoder(
                appContext.getSystemService(StorageManager::class.java),
                PhotoBudget(appContext.getSystemService(ActivityManager::class.java).memoryClass),
            ),
        )

    /**
     * Video players bound to one item and one session generation (ADR 0016); created
     * eagerly so Media3's logging is off before any player exists.
     */
    val videos: SessionVideoPlayer<VaultDatabaseHandle> =
        SessionVideoPlayer(appContext, session, { RoomMediaRepository(it.database) }, objectStore)

    /** Unfinished import operations are reconciled at every unlock (ADR 0011 D4, ADR 0012 D5). */
    val importReconciliation =
        UnlockMaintenance(session.isUnlocked, session.generations, applicationScope, everyUnlock = true) {
            importer.reconcileOperations()
        }

    /**
     * Orphan maintenance, once per process after the first unlock, again after a deletion
     * that left files behind (ADR 0018, D5); cancelled by each lock.
     */
    val storageMaintenance =
        UnlockMaintenance(session.isUnlocked, session.generations, applicationScope) {
            val handle = session.databaseOrNull() ?: return@UnlockMaintenance false
            ObjectReconciler(storageLayout, RoomObjectReferences(handle.database), activeObjectNames).reconcile()
            true
        }

    /**
     * Vault item deletion (ADR 0018): refused while the importer is not idle,
     * evicts the deleted thumbnails and re-arms orphan maintenance when a file stays behind.
     */
    val mediaDeleter =
        MediaDeleter(
            imports = importer,
            files = StoreMediaFiles(objectStore),
            onFilesPending = storageMaintenance::requestPass,
            evictThumbnails = images::evict,
        )

    /**
     * Export to the device's gallery (ADR 0021), cancelled by every lock. Created with the
     * container so pending copies of a process that died are deleted at startup, without an unlock.
     */
    val exporter: MediaExporter<VaultDatabaseHandle> =
        MediaExporter(
            session = session,
            mediaOf = { RoomMediaRepository(it.database) },
            store = objectStore,
            gallery = MediaStoreSharedGallery(appContext),
            naming = ExportNaming(MimeTypeMap.getSingleton()::getExtensionFromMimeType),
            deleter = mediaDeleter,
            scope = applicationScope,
        )

    /** Deletion results that outlive the viewer or player that produced them; cleared at every lock. */
    val deletionNotices = DeletionNotices()

    init {
        applicationScope.launch { session.generations.drop(1).collect { deletionNotices.consume() } }
        storageMaintenance.start()
        importReconciliation.start()
    }
}

/** The container of the running [VaultApplication], for ViewModel factories. */
fun CreationExtras.vaultContainer(): AppContainer =
    (checkNotNull(this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]) as VaultApplication).container
