package dev.myvault.core.session

import dev.myvault.core.crypto.ContentKeyset
import dev.myvault.core.security.UnlockedVaultKeys
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Races between unlocking and locking (ADR 0009, D3). */
@OptIn(ExperimentalCoroutinesApi::class)
class VaultSessionTest {
    class FakeHandle : AutoCloseable {
        var closed = false

        override fun close() {
            closed = true
        }
    }

    private fun keys() = UnlockedVaultKeys(ContentKeyset.generate(), ByteArray(32) { 1 })

    private fun TestScope.session(open: suspend (UnlockedVaultKeys) -> FakeHandle = { FakeHandle() }) =
        VaultSession(open, closeScope = backgroundScope, closeDispatcher = UnconfinedTestDispatcher(testScheduler))

    @Test
    fun openInstallsKeysAndDatabase() =
        runTest {
            val handle = FakeHandle()
            val session = session { handle }
            val keys = keys()
            assertEquals(VaultSession.OpenResult.OPENED, session.open(session.currentGeneration(), keys))
            assertTrue(session.isUnlocked.value)
            assertSame(handle, session.databaseOrNull())
            assertEquals(false, session.withKeys { it.isClosed })
        }

    @Test
    fun lockWipesKeysAndClosesDatabase() =
        runTest {
            val handle = FakeHandle()
            val session = session { handle }
            val keys = keys()
            session.open(session.currentGeneration(), keys)
            session.lock()
            runCurrent()
            assertFalse(session.isUnlocked.value)
            assertTrue(keys.isClosed)
            assertTrue(handle.closed)
            assertNull(session.databaseOrNull())
            assertNull(session.withKeys { it })
        }

    @Test
    fun lockDuringDatabaseOpenDiscardsTheLateUnlock() =
        runTest {
            val opening = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val handle = FakeHandle()
            val session =
                session {
                    opening.complete(Unit)
                    release.await()
                    handle
                }
            val keys = keys()
            val generation = session.currentGeneration()
            val result = async(UnconfinedTestDispatcher(testScheduler)) { session.open(generation, keys) }
            opening.await()

            session.lock()
            release.complete(Unit)

            assertEquals(VaultSession.OpenResult.SUPERSEDED, result.await())
            runCurrent()
            assertFalse(session.isUnlocked.value)
            assertTrue(keys.isClosed)
            assertTrue(handle.closed)
            assertNull(session.databaseOrNull())
        }

    @Test
    fun unlockStartedBeforeALockNeverOpens() =
        runTest {
            var opened = 0
            val session =
                session {
                    opened++
                    FakeHandle()
                }
            // Generation read when the PIN derivation started; the app went to the background meanwhile.
            val generation = session.currentGeneration()
            session.lock()
            val keys = keys()
            assertEquals(VaultSession.OpenResult.SUPERSEDED, session.open(generation, keys))
            assertEquals(0, opened)
            assertTrue(keys.isClosed)
            assertFalse(session.isUnlocked.value)
        }

    @Test
    fun failedOpenClosesKeysAndStaysLocked() =
        runTest {
            val session = session { error("cannot open") }
            val keys = keys()
            val failure = runCatching { session.open(session.currentGeneration(), keys) }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertTrue(keys.isClosed)
            assertFalse(session.isUnlocked.value)
        }

    @Test
    fun secondOpenInTheSameGenerationKeepsTheFirst() =
        runTest {
            val handles = mutableListOf<FakeHandle>()
            val session = session { FakeHandle().also(handles::add) }
            val generation = session.currentGeneration()
            val first = keys()
            val second = keys()
            assertEquals(VaultSession.OpenResult.OPENED, session.open(generation, first))
            assertEquals(VaultSession.OpenResult.OPENED, session.open(generation, second))
            runCurrent()
            assertFalse(first.isClosed)
            assertTrue(second.isClosed)
            assertFalse(handles[0].closed)
            assertTrue(handles[1].closed)
            assertSame(handles[0], session.databaseOrNull())
        }

    @Test
    fun everyLockAdvancesTheGeneration() =
        runTest {
            val session = session()
            val start = session.generations.value
            session.lock()
            session.lock()
            assertEquals(start + 2, session.generations.value)
            assertEquals(session.currentGeneration(), session.generations.value)
        }

    @Test
    fun reopenWaitsForThePreviousHandleToClose() =
        runTest {
            val events = mutableListOf<String>()
            var count = 0
            val session =
                VaultSession(
                    openDatabase = {
                        val id = ++count
                        events += "open$id"
                        object : AutoCloseable {
                            override fun close() {
                                events += "close$id"
                            }
                        }
                    },
                    closeScope = backgroundScope,
                    closeDispatcher = StandardTestDispatcher(testScheduler),
                )
            session.open(session.currentGeneration(), keys())
            session.lock()
            session.open(session.currentGeneration(), keys())
            assertEquals(listOf("open1", "close1", "open2"), events)
        }

    @Test
    fun awaitPendingCloseReturnsOnlyAfterTheReleasedHandleIsClosed() =
        runTest {
            val closing = CompletableDeferred<Unit>()
            val handle =
                object : AutoCloseable {
                    var closed = false

                    override fun close() {
                        closed = true
                    }
                }
            val dispatcher = StandardTestDispatcher(testScheduler)
            val session = VaultSession({ handle }, closeScope = backgroundScope, closeDispatcher = dispatcher)
            session.awaitPendingClose()
            session.open(session.currentGeneration(), keys())
            session.lock()
            assertFalse(handle.closed)
            val waiter = async { session.awaitPendingClose().also { closing.complete(Unit) } }
            runCurrent()
            assertTrue(handle.closed)
            waiter.await()
            assertTrue(closing.isCompleted)
        }
}
