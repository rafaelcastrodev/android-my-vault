package dev.myvault

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.core.database.VaultDatabaseFactory
import dev.myvault.core.session.GateState
import dev.myvault.feature.lock.UnrecoverableTags
import dev.myvault.testing.VaultTestRule
import dev.myvault.testing.typePin
import dev.myvault.testing.waitForTag
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.util.Random

/**
 * ADR 0020, D5 on the device: the real vault, locked, with its SQLCipher file
 * damaged before the PIN is typed. The right PIN opens the slot; the
 * database then fails with SQLite's "not a database" error and the gate
 * switches to the blocking screen with its own message. Nothing is deleted.
 */
@RunWith(AndroidJUnit4::class)
class DatabaseCorruptionTest {
    private val vault = VaultTestRule(VaultTestRule.Initial.LOCKED)

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val databaseFile: File get() = VaultDatabaseFactory.defaultDatabaseFile(context)
    private lateinit var slotBefore: ByteArray
    private var damagedSize = 0L

    private val corrupt =
        object : ExternalResource() {
            override fun before() {
                // The lock closes the handle in the background.
                Thread.sleep(CLOSE_GRACE_MS)
                check(databaseFile.length() >= 2 * PAGE_SIZE) { "unexpected database size" }
                slotBefore = File(VaultTestRule.vaultDirectory(), "keys/pin.slot").readBytes()
            }
        }
    private val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(vault).around(corrupt).around(composeRule)

    private fun unlockAndExpectTheDatabaseScreen() {
        damagedSize = databaseFile.length()
        composeRule.typePin(VaultTestRule.PIN)
        composeRule.waitForTag(UnrecoverableTags.DATABASE_MESSAGE)
        composeRule.onNodeWithTag(UnrecoverableTags.ROOT).assertExists()
        assertEquals(GateState.DATABASE_UNREADABLE, vault.container.vaultAccess.gateState.value)
        assertTrue(!vault.container.session.isUnlocked.value)
        assertEquals("nothing is deleted or rewritten", damagedSize, databaseFile.length())
        assertArrayEquals(slotBefore, File(VaultTestRule.vaultDirectory(), "keys/pin.slot").readBytes())
    }

    @Test
    fun damagedFirstPageBlocksWithTheDatabaseMessage() {
        RandomAccessFile(databaseFile, "rw").use { file ->
            file.seek(0)
            file.write(ByteArray(PAGE_SIZE).also { Random(1).nextBytes(it) })
        }
        unlockAndExpectTheDatabaseScreen()
    }

    @Test
    fun damagedPagesAfterTheFirstBlockWithTheDatabaseMessage() {
        RandomAccessFile(databaseFile, "rw").use { file ->
            val garbage = ByteArray(PAGE_SIZE)
            var offset = PAGE_SIZE.toLong()
            var seed = 2
            while (offset < file.length()) {
                Random(seed++.toLong()).nextBytes(garbage)
                file.seek(offset)
                file.write(garbage)
                offset += PAGE_SIZE
            }
        }
        unlockAndExpectTheDatabaseScreen()
    }

    private companion object {
        /** SQLCipher 4 default page size. */
        const val PAGE_SIZE = 4096
        const val CLOSE_GRACE_MS = 1_000L
    }
}
