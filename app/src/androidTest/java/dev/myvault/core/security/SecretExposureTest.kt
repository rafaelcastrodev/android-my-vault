package dev.myvault.core.security

import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.streamingaead.AesGcmHkdfStreamingKey
import com.google.crypto.tink.streamingaead.StreamingAeadConfig2026
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.crypto.VaultCryptoException
import dev.myvault.core.database.VaultDatabaseOpener
import dev.myvault.core.session.CreateResult
import dev.myvault.core.session.GateState
import dev.myvault.core.session.PinChangeResult
import dev.myvault.core.session.PinCheck
import dev.myvault.core.session.PinUnlockResult
import dev.myvault.core.session.VaultAccess
import dev.myvault.core.session.VaultSession
import dev.myvault.core.storage.ObjectNameGenerator
import dev.myvault.data.folder.RoomFolderRepository
import dev.myvault.domain.model.FolderName
import dev.myvault.domain.model.FolderNameResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

/**
 * M3 acceptance on the device: after creating, unlocking (right and wrong
 * PIN), changing the PIN, rotating and reading objects through every
 * decryption path, no key, PIN or plaintext appears in logcat or in any
 * file of the app, and no decrypted file is left behind.
 */
@RunWith(AndroidJUnit4::class)
class SecretExposureTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val alias = "dev.myvault.test.${UUID.randomUUID()}"
    private val directory = File(context.noBackupFilesDir, "test-exposure-${UUID.randomUUID()}")
    private val store = KeystoreSlotKeyStore(alias)
    private val bioStore = KeystoreBiometricKeyStore("$alias.bio")
    private val names = ObjectNameGenerator()

    @After
    fun tearDown() {
        store.delete()
        bioStore.delete()
        directory.deleteRecursively()
    }

    private fun shell(command: String): String =
        instrumentation.uiAutomation.executeShellCommand(command).let { descriptor ->
            android.os.ParcelFileDescriptor
                .AutoCloseInputStream(descriptor)
                .use { String(it.readBytes()) }
        }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private fun allAppFiles(): List<File> {
        val roots =
            listOfNotNull(context.dataDir, context.externalCacheDir) +
                context.getExternalFilesDirs(null).filterNotNull()
        return roots.flatMap { root -> root.walkTopDown().filter { it.isFile && it.canRead() }.toList() }.distinct()
    }

    private fun File.contains(needle: ByteArray): Boolean {
        val window = needle.size
        val buffer = ByteArray(1 shl 16)
        var carry = ByteArray(0)
        inputStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) return false
                val chunk = carry + buffer.copyOf(read)
                if (chunk.indexOf(needle) >= 0) return true
                carry = chunk.copyOfRange(maxOf(0, chunk.size - window + 1), chunk.size)
            }
        }
    }

    private fun ByteArray.indexOf(needle: ByteArray): Int {
        outer@ for (start in 0..size - needle.size) {
            for (offset in needle.indices) if (this[start + offset] != needle[offset]) continue@outer
            return start
        }
        return -1
    }

    @Test
    fun noSecretOrPlaintextLeaksToLogcatOrFiles() =
        runBlocking<Unit> {
            shell("logcat -c")
            val manager = VaultKeyManager(directory, store)
            val pins = listOf("802613", "591847", "802614")

            val created = manager.create(Pin.of(pins[0].toCharArray()))
            val wrong = runCatching { manager.unlock(Pin.of(pins[2].toCharArray())) }
            assertTrue(wrong.exceptionOrNull() is VaultKeyException.InvalidPin)
            manager.changePin(Pin.of(pins[0].toCharArray()), Pin.of(pins[1].toCharArray()))
            val keys = manager.rotateContentKey(Pin.of(pins[1].toCharArray()))

            // Plaintext with a random marker in every 4 KiB block.
            val marker = ByteArray(32).also(SecureRandom()::nextBytes)
            val plaintext = ByteArray(512 * 1024) { (it % 251).toByte() }
            for (offset in plaintext.indices step 4096) marker.copyInto(plaintext, offset)
            val name = names.next()
            val objectFile = File(directory, name)
            objectFile.outputStream().use { out ->
                keys.objectCipher.newEncryptingStream(out, ObjectKind.CONTENT, name).use { it.write(plaintext) }
            }
            val streamed =
                objectFile.inputStream().use {
                    keys.objectCipher.newDecryptingStream(it, ObjectKind.CONTENT, name).readBytes()
                }
            assertTrue(streamed.contentEquals(plaintext))
            FileChannel.open(objectFile.toPath(), StandardOpenOption.READ).use { source ->
                keys.objectCipher.newSeekableDecryptingChannel(source, ObjectKind.CONTENT, name).use { channel ->
                    channel.position(300_000)
                    assertEquals(4096, channel.read(ByteBuffer.allocate(4096)))
                }
            }
            val corrupted = objectFile.readBytes().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
            val failure =
                runCatching {
                    keys.objectCipher
                        .newDecryptingStream(
                            corrupted.inputStream(),
                            ObjectKind.CONTENT,
                            name,
                        ).readBytes()
                }
            assertTrue(failure.exceptionOrNull() is VaultCryptoException.AuthenticationFailed)

            val databaseKey = keys.copyDatabaseKey()
            val handle =
                TinkProtoKeysetFormat.parseKeyset(
                    keys.contentKeyset.serialize(),
                    InsecureSecretKeyAccess.get(),
                    StreamingAeadConfig2026.get(),
                )
            val keyMaterial =
                (0 until handle.size()).map {
                    (
                        handle
                            .getAt(
                                it,
                            ).key as AesGcmHkdfStreamingKey
                    ).initialKeyMaterial.toByteArray(InsecureSecretKeyAccess.get())
                }

            // Logcat of this process (instrumentation and app share it).
            val log = shell("logcat -d -v raw --pid=${Process.myPid()}")
            val textSecrets =
                pins + name + listOf(databaseKey.hex(), Base64.getEncoder().encodeToString(databaseKey)) +
                    keyMaterial.flatMap { listOf(it.hex(), Base64.getEncoder().encodeToString(it)) } +
                    marker.hex()
            textSecrets.forEach { secret ->
                assertTrue("secret found in logcat", !log.contains(secret, ignoreCase = true))
            }

            // Every readable file of the app: internal storage, caches, external app dirs.
            val binarySecrets =
                pins.flatMap { listOf(it.toByteArray(Charsets.US_ASCII), it.toByteArray(Charsets.UTF_16LE)) } +
                    listOf(databaseKey, marker) + keyMaterial
            val files = allAppFiles()
            assertTrue(files.any { it == objectFile })
            files.forEach { file ->
                binarySecrets.forEach { secret -> assertTrue("secret found in a file", !file.contains(secret)) }
            }

            // Only the slot and the encrypted object exist in the vault directory: no plaintext copy.
            assertEquals(setOf(VaultKeyManager.PIN_SLOT_FILE_NAME, name), directory.list()!!.toSet())
            created.close()
            keys.close()
        }

    /**
     * M4: the whole access flow (create, open the database, lock, wrong PIN,
     * attempt state, right PIN, biometric key generation) and, since M14, a
     * PIN change with the old PIN refused afterwards, leaves no PIN,
     * database key, keyset material or database content in logcat or in any
     * file of the app.
     */
    @Test
    fun accessFlowLeaksNoSecret() =
        runBlocking<Unit> {
            shell("logcat -c")
            val keyDirectory = File(directory, "keys")
            val biometricSlot = BiometricSlotManager(keyDirectory, bioStore)
            val keyManager = VaultKeyManager(keyDirectory, store, biometricSlot = biometricSlot)
            val attempts =
                PinAttemptLimiter(
                    File(keyDirectory, PinAttemptLimiter.FILE_NAME),
                    AndroidBootClock(context.contentResolver),
                )
            val opener = VaultDatabaseOpener(context, File(directory, "vault.db"))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = VaultSession(opener::open, scope)
            val access =
                VaultAccess(
                    keyManager,
                    biometricSlot,
                    attempts,
                    session,
                    opener::databaseExists,
                    AndroidBiometricAvailability(context),
                    scope,
                )
            access.refresh()
            withTimeout(5_000) { access.gateState.first { it == GateState.FIRST_ACCESS } }
            // Current, wrong and new PIN of the change: none may leak.
            val pins = listOf("730194", "730195", "468023")

            assertEquals(CreateResult.Created, access.createVault(Pin.of(pins[0].toCharArray())))
            val databaseKey = checkNotNull(session.withKeys { it.copyDatabaseKey() })
            val serializedKeyset = checkNotNull(session.withKeys { it.contentKeyset.serialize() })
            val marker = "PastaMarcadorM4-${UUID.randomUUID()}"
            RoomFolderRepository(checkNotNull(session.databaseOrNull()).database)
                .create((FolderName.parse(marker) as FolderNameResult.Valid).name)
            access.finishSetup()
            access.lock()

            assertEquals(PinUnlockResult.WrongPin(0), access.unlockWithPin(Pin.of(pins[1].toCharArray())))
            assertEquals(PinUnlockResult.Unlocked, access.unlockWithPin(Pin.of(pins[0].toCharArray())))
            assertEquals(GateState.UNLOCKED, access.gateState.value)

            // M14 (ADR 0019, D3): PIN change from settings, then both PINs are tried again.
            assertEquals(PinCheck.Verified, access.verifyCurrentPin(Pin.of(pins[0].toCharArray())))
            assertEquals(PinChangeResult.CHANGED, access.changePin(Pin.of(pins[2].toCharArray())))
            access.lock()
            assertEquals(PinUnlockResult.WrongPin(0), access.unlockWithPin(Pin.of(pins[0].toCharArray())))
            assertEquals(PinUnlockResult.Unlocked, access.unlockWithPin(Pin.of(pins[2].toCharArray())))
            // Generates K_bio; the slot cannot be sealed without a fingerprint, so the enrollment is dropped.
            if (access.isBiometricAvailable()) biometricSlot.beginEnrollment()
            access.lock()
            // Let the database close in the background before scanning the files.
            delay(500)
            scope.cancel()

            val handle =
                TinkProtoKeysetFormat.parseKeyset(
                    serializedKeyset,
                    InsecureSecretKeyAccess.get(),
                    StreamingAeadConfig2026.get(),
                )
            val keyMaterial =
                (0 until handle.size()).map {
                    (
                        handle
                            .getAt(
                                it,
                            ).key as AesGcmHkdfStreamingKey
                    ).initialKeyMaterial.toByteArray(InsecureSecretKeyAccess.get())
                }

            val log = shell("logcat -d -v raw --pid=${Process.myPid()}")
            val textSecrets =
                pins + marker + listOf(databaseKey.hex(), Base64.getEncoder().encodeToString(databaseKey)) +
                    keyMaterial.flatMap { listOf(it.hex(), Base64.getEncoder().encodeToString(it)) }
            textSecrets.forEach { secret ->
                assertTrue("secret found in logcat", !log.contains(secret, ignoreCase = true))
            }

            val binarySecrets =
                pins.flatMap { listOf(it.toByteArray(Charsets.US_ASCII), it.toByteArray(Charsets.UTF_16LE)) } +
                    listOf(databaseKey, marker.toByteArray(Charsets.UTF_8)) + keyMaterial
            val files = allAppFiles()
            assertTrue(files.any { it.name == "vault.db" })
            files.forEach { file ->
                binarySecrets.forEach { secret -> assertTrue("secret found in a file", !file.contains(secret)) }
            }
            assertEquals(
                setOf(VaultKeyManager.PIN_SLOT_FILE_NAME, PinAttemptLimiter.FILE_NAME),
                keyDirectory.list()!!.toSet(),
            )
        }
}
