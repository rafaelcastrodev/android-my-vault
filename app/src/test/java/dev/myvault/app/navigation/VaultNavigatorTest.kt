package dev.myvault.app.navigation

import dev.myvault.app.navigation.VaultNavigator.Companion.isFullScreen
import dev.myvault.data.video.VideoRef
import dev.myvault.data.viewer.PhotoRef
import dev.myvault.domain.model.SortOrder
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

    @Test
    fun videoOpensAboveTheGalleryAndBackReturns() {
        navigator.openVideo(VideoRef("video-id"))
        val stack = navigator.backStack.value
        assertEquals(2, stack.size)
        val player = stack.last() as VaultRoute.Player
        assertEquals(VideoRef("video-id"), player.video)
        assertEquals(TopLevelDestination.GALLERY, navigator.currentTopLevel)
        assertTrue(player.isFullScreen)
        assertTrue(navigator.goBack())
        assertEquals(listOf(VaultRoute.Gallery), navigator.backStack.value)
    }

    @Test
    fun aSecondRequestWhileAFullScreenRouteIsOpenIsIgnored() {
        navigator.openVideo(VideoRef("first"))
        navigator.openVideo(VideoRef("second"))
        navigator.openPhoto(PhotoRef("photo", java.time.Instant.EPOCH), SortOrder.NEWEST_FIRST)
        assertEquals(2, navigator.backStack.value.size)
        assertEquals(VideoRef("first"), (navigator.backStack.value.last() as VaultRoute.Player).video)
        navigator.reset()
        navigator.openPhoto(PhotoRef("photo", java.time.Instant.EPOCH), SortOrder.NEWEST_FIRST)
        navigator.openVideo(VideoRef("video"))
        assertTrue(navigator.backStack.value.last() is VaultRoute.Viewer)
        assertEquals(2, navigator.backStack.value.size)
    }

    @Test
    fun lockDiscardsThePlayer() {
        navigator.openVideo(VideoRef("video-id"))
        navigator.reset()
        assertEquals(listOf(VaultRoute.Gallery), navigator.backStack.value)
    }

    @Test
    fun playerRouteHidesTheVideoId() {
        val route = VaultRoute.Player(VideoRef("video-id"))
        assertFalse(route.toString().contains("video-id"))
        assertFalse(route.video.toString().contains("video-id"))
        assertFalse(VaultRoute.Gallery.isFullScreen)
    }
}
