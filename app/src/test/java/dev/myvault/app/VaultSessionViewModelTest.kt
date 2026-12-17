package dev.myvault.app

import dev.myvault.app.navigation.TopLevelDestination
import dev.myvault.app.navigation.VaultRoute
import org.junit.Assert.assertEquals
import org.junit.Test

class VaultSessionViewModelTest {
    private val session = VaultSessionViewModel()

    @Test
    fun startsLocked() {
        assertEquals(LockState.LOCKED, session.lockState.value)
    }

    @Test
    fun unlockOpensAtGallery() {
        session.unlock()
        assertEquals(LockState.UNLOCKED, session.lockState.value)
        assertEquals(listOf(VaultRoute.Gallery), session.navigator.backStack.value)
    }

    @Test
    fun lockDiscardsTheBackStack() {
        session.unlock()
        session.navigator.selectTopLevel(TopLevelDestination.SETTINGS)

        session.lock()

        assertEquals(LockState.LOCKED, session.lockState.value)
        assertEquals(listOf(VaultRoute.Gallery), session.navigator.backStack.value)
    }

    @Test
    fun unlockAfterLockStartsFresh() {
        session.unlock()
        session.navigator.selectTopLevel(TopLevelDestination.FOLDERS)
        session.lock()

        session.unlock()

        assertEquals(listOf(VaultRoute.Gallery), session.navigator.backStack.value)
    }
}
