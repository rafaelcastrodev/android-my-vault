package dev.myvault.domain.model

import dev.myvault.domain.model.ImportStatus.COMPLETED
import dev.myvault.domain.model.ImportStatus.COPYING
import dev.myvault.domain.model.ImportStatus.ENCRYPTING
import dev.myvault.domain.model.ImportStatus.FAILED
import dev.myvault.domain.model.ImportStatus.ORIGINAL_DELETE_REQUESTED
import dev.myvault.domain.model.ImportStatus.ORIGINAL_REMAINS
import dev.myvault.domain.model.ImportStatus.READY_TO_DELETE_ORIGINAL
import dev.myvault.domain.model.ImportStatus.SELECTED
import dev.myvault.domain.model.ImportStatus.VERIFYING
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportStateMachineTest {
    @Test
    fun happyPathIsAllowed() {
        val path =
            listOf(
                SELECTED,
                COPYING,
                ENCRYPTING,
                VERIFYING,
                READY_TO_DELETE_ORIGINAL,
                ORIGINAL_DELETE_REQUESTED,
                COMPLETED,
            )
        path.zipWithNext().forEach { (from, to) ->
            assertTrue("$from -> $to", ImportStateMachine.canTransition(from, to))
        }
    }

    @Test
    fun failureBeforeValidationEndsInFailed() {
        listOf(SELECTED, COPYING, ENCRYPTING, VERIFYING).forEach {
            assertTrue(ImportStateMachine.canTransition(it, FAILED))
            assertFalse(ImportStateMachine.canTransition(it, ORIGINAL_REMAINS))
        }
    }

    @Test
    fun afterValidationTheOriginalRemainsInsteadOfFailing() {
        listOf(READY_TO_DELETE_ORIGINAL, ORIGINAL_DELETE_REQUESTED).forEach {
            assertTrue(ImportStateMachine.canTransition(it, ORIGINAL_REMAINS))
            assertFalse(ImportStateMachine.canTransition(it, FAILED))
        }
    }

    @Test
    fun terminalStatesHaveNoTransitions() {
        ImportStatus.entries.filter { it.isTerminal }.forEach { terminal ->
            assertTrue(ImportStateMachine.allowedFrom(terminal).isEmpty())
            ImportStatus.entries.forEach { assertFalse(ImportStateMachine.canTransition(terminal, it)) }
        }
    }

    @Test
    fun terminalSetMatchesSpec() {
        assertEquals(setOf(COMPLETED, ORIGINAL_REMAINS, FAILED), ImportStatus.entries.filter { it.isTerminal }.toSet())
    }

    @Test
    fun cannotSkipValidation() {
        assertFalse(ImportStateMachine.canTransition(SELECTED, READY_TO_DELETE_ORIGINAL))
        assertFalse(ImportStateMachine.canTransition(ENCRYPTING, READY_TO_DELETE_ORIGINAL))
        assertFalse(ImportStateMachine.canTransition(VERIFYING, ORIGINAL_DELETE_REQUESTED))
        assertFalse(ImportStateMachine.canTransition(READY_TO_DELETE_ORIGINAL, COMPLETED))
    }

    @Test
    fun noSelfTransitions() {
        ImportStatus.entries.forEach { assertFalse(ImportStateMachine.canTransition(it, it)) }
    }

    @Test
    fun everyStateIsReachableFromSelected() {
        val reached = mutableSetOf(SELECTED)
        var frontier = setOf(SELECTED)
        while (frontier.isNotEmpty()) {
            frontier = frontier.flatMap { ImportStateMachine.allowedFrom(it) }.filter { reached.add(it) }.toSet()
        }
        assertEquals(ImportStatus.entries.toSet(), reached)
    }

    @Test
    fun mediaItemRequiredOnceTheCopyIsPersisted() {
        assertTrue(ImportStateMachine.requiresMediaItem(READY_TO_DELETE_ORIGINAL))
        assertTrue(ImportStateMachine.requiresMediaItem(ORIGINAL_DELETE_REQUESTED))
        assertTrue(ImportStateMachine.requiresMediaItem(COMPLETED))
        assertFalse(ImportStateMachine.requiresMediaItem(FAILED))
        assertFalse(ImportStateMachine.requiresMediaItem(VERIFYING))
    }

    @Test
    fun errorCodeRejectsPathsAndUris() {
        ImportErrorCode("SOURCE_UNREADABLE")
        listOf("content://media/1", "/sdcard/DCIM/a.jpg", "lowercase", "", "A".repeat(49)).forEach {
            assertTrue(runCatching { ImportErrorCode(it) }.isFailure)
        }
    }
}
