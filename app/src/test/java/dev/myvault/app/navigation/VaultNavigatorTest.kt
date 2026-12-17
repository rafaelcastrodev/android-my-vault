package dev.myvault.app.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultNavigatorTest {
    private val navigator = VaultNavigator()

    @Test
    fun startsAtGallery() {
        assertEquals(listOf(VaultRoute.Gallery), navigator.backStack.value)
        assertEquals(TopLevelDestination.GALLERY, navigator.currentTopLevel)
    }

    @Test
    fun selectingTopLevelKeepsGalleryAsRoot() {
        navigator.selectTopLevel(TopLevelDestination.FOLDERS)
        assertEquals(listOf(VaultRoute.Gallery, VaultRoute.Folders), navigator.backStack.value)
        assertEquals(TopLevelDestination.FOLDERS, navigator.currentTopLevel)
    }

    @Test
    fun switchingBetweenTabsDoesNotGrowTheStack() {
        navigator.selectTopLevel(TopLevelDestination.FOLDERS)
        navigator.selectTopLevel(TopLevelDestination.SETTINGS)
        navigator.selectTopLevel(TopLevelDestination.SETTINGS)
        assertEquals(listOf(VaultRoute.Gallery, VaultRoute.Settings), navigator.backStack.value)
    }

    @Test
    fun selectingGalleryClearsOtherTabs() {
        navigator.selectTopLevel(TopLevelDestination.SETTINGS)
        navigator.selectTopLevel(TopLevelDestination.GALLERY)
        assertEquals(listOf(VaultRoute.Gallery), navigator.backStack.value)
    }

    @Test
    fun backFromTabReturnsToGallery() {
        navigator.selectTopLevel(TopLevelDestination.FOLDERS)
        assertTrue(navigator.goBack())
        assertEquals(listOf(VaultRoute.Gallery), navigator.backStack.value)
    }

    @Test
    fun backAtRootIsLeftToTheSystem() {
        assertFalse(navigator.goBack())
        assertEquals(listOf(VaultRoute.Gallery), navigator.backStack.value)
    }

    @Test
    fun resetDiscardsEverythingAboveRoot() {
        navigator.selectTopLevel(TopLevelDestination.SETTINGS)
        navigator.reset()
        assertEquals(listOf(VaultRoute.Gallery), navigator.backStack.value)
    }

    @Test
    fun everyTopLevelRouteMapsBackToItsDestination() {
        TopLevelDestination.entries.forEach { destination ->
            assertEquals(destination, TopLevelDestination.of(destination.route))
        }
    }

    @Test
    fun currentTopLevelFallsBackToStartForEmptyStack() {
        assertEquals(TopLevelDestination.START, VaultNavigator.currentTopLevelOf(emptyList()))
    }
}
