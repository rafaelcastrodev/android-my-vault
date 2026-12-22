package dev.myvault.app.navigation

import dev.myvault.app.navigation.VaultNavigator.Companion.isFullScreen
import dev.myvault.data.video.VideoRef
import dev.myvault.data.viewer.PhotoRef
import dev.myvault.domain.model.MediaScope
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

    @Test
    fun aFolderOpensAboveTheFolderListOnly() {
        navigator.openFolder(MediaScope.InFolder("folder-id"))
        assertEquals(listOf(VaultRoute.Gallery), navigator.backStack.value)

        navigator.selectTopLevel(TopLevelDestination.FOLDERS)
        navigator.openFolder(MediaScope.All)
        assertEquals(2, navigator.backStack.value.size)
        navigator.openFolder(MediaScope.InFolder("folder-id"))
        navigator.openFolder(MediaScope.Unfiled)
        val stack = navigator.backStack.value
        assertEquals(3, stack.size)
        val route = stack.last() as VaultRoute.FolderContent
        assertEquals(MediaScope.InFolder("folder-id"), route.scope)
        assertEquals(TopLevelDestination.FOLDERS, navigator.currentTopLevel)
        assertFalse(route.isFullScreen)
        assertFalse(route.toString().contains("folder-id"))
    }

    @Test
    fun eachOpeningGetsANewToken() {
        navigator.selectTopLevel(TopLevelDestination.FOLDERS)
        navigator.openFolder(MediaScope.Unfiled)
        val first = (navigator.backStack.value.last() as VaultRoute.FolderContent).token
        navigator.goBack()
        navigator.openFolder(MediaScope.Unfiled)
        val second = (navigator.backStack.value.last() as VaultRoute.FolderContent).token
        assertTrue(second != first)
    }

    @Test
    fun aPhotoFromAFolderKeepsTheFolderBelowAndItsScope() {
        navigator.selectTopLevel(TopLevelDestination.FOLDERS)
        navigator.openFolder(MediaScope.InFolder("folder-id"))
        navigator.openPhoto(
            PhotoRef("photo", java.time.Instant.EPOCH),
            SortOrder.NEWEST_FIRST,
            MediaScope.InFolder("folder-id"),
        )

        val viewer = navigator.backStack.value.last() as VaultRoute.Viewer
        assertEquals(MediaScope.InFolder("folder-id"), viewer.scope)
        assertEquals(4, navigator.backStack.value.size)
        navigator.closeFolder()
        assertEquals("closeFolder only pops a folder on top", 4, navigator.backStack.value.size)
        assertTrue(navigator.goBack())
        assertTrue(navigator.backStack.value.last() is VaultRoute.FolderContent)
        navigator.closeFolder()
        assertEquals(listOf(VaultRoute.Gallery, VaultRoute.Folders), navigator.backStack.value)
    }

    @Test
    fun lockDiscardsTheOpenFolder() {
        navigator.selectTopLevel(TopLevelDestination.FOLDERS)
        navigator.openFolder(MediaScope.Unfiled)
        navigator.reset()
        assertEquals(listOf(VaultRoute.Gallery), navigator.backStack.value)
    }

    @Test
    fun aPhotoFromTheGalleryIsScopedToEverything() {
        navigator.openPhoto(PhotoRef("photo", java.time.Instant.EPOCH), SortOrder.NEWEST_FIRST)
        assertEquals(MediaScope.All, (navigator.backStack.value.last() as VaultRoute.Viewer).scope)
    }

    @Test
    fun licensesOpenOnlyAboveSettingsAndBackReturnsThere() {
        navigator.openLicenses()
        assertEquals(listOf(VaultRoute.Gallery), navigator.backStack.value)
        navigator.selectTopLevel(TopLevelDestination.SETTINGS)
        navigator.openLicenses()
        navigator.openLicenses()
        assertEquals(listOf(VaultRoute.Gallery, VaultRoute.Settings, VaultRoute.Licenses), navigator.backStack.value)
        assertEquals(TopLevelDestination.SETTINGS, navigator.currentTopLevel)
        navigator.goBack()
        assertEquals(listOf(VaultRoute.Gallery, VaultRoute.Settings), navigator.backStack.value)
    }
}
