package dev.myvault.app.navigation

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteItem
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffoldDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import coil3.ImageLoader
import dev.myvault.data.media.MediaExportGateway
import dev.myvault.feature.export.ExportStatusHost
import dev.myvault.feature.folders.FolderContentRoute
import dev.myvault.feature.folders.FoldersRoute
import dev.myvault.feature.gallery.GalleryRoute
import dev.myvault.feature.settings.LicensesRoute
import dev.myvault.feature.settings.SettingsRoute
import dev.myvault.feature.video.PlayerRoute
import dev.myvault.feature.viewer.ViewerRoute

object VaultNavTags {
    fun item(destination: TopLevelDestination): String = "nav_item_${destination.name.lowercase()}"
}

/**
 * Unlocked area: adaptive navigation (bottom bar on compact width, rail otherwise) around a
 * Navigation 3 [NavDisplay] driven by [navigator]. The progress and result of [exporter] are
 * shown above every route (ADR 0021).
 */
@Composable
fun VaultNavHost(
    navigator: VaultNavigator,
    onLock: () -> Unit,
    imageLoader: ImageLoader,
    exporter: MediaExportGateway,
    modifier: Modifier = Modifier,
) {
    val backStack by navigator.backStack.collectAsState()
    val current = VaultNavigator.currentTopLevelOf(backStack)
    NavigationSuiteScaffold(
        modifier = modifier,
        navigationSuiteType =
            if (with(VaultNavigator) { backStack.last().isFullScreen }) {
                NavigationSuiteType.None
            } else {
                NavigationSuiteScaffoldDefaults.navigationSuiteType(currentWindowAdaptiveInfoV2())
            },
        navigationItems = {
            TopLevelDestination.entries.forEach { destination ->
                val selected = destination == current
                NavigationSuiteItem(
                    selected = selected,
                    onClick = { navigator.selectTopLevel(destination) },
                    icon = {
                        Icon(
                            painter =
                                painterResource(
                                    if (selected) destination.selectedIcon else destination.icon,
                                ),
                            contentDescription = null,
                        )
                    },
                    label = { Text(text = stringResource(destination.label)) },
                    modifier = Modifier.testTag(VaultNavTags.item(destination)),
                )
            }
        },
    ) {
        NavDisplay(
            backStack = backStack,
            onBack = { navigator.goBack() },
            entryDecorators =
                listOf(
                    rememberSaveableStateHolderNavEntryDecorator(),
                    rememberViewModelStoreNavEntryDecorator(),
                ),
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            popTransitionSpec = { fadeIn() togetherWith fadeOut() },
            entryProvider =
                entryProvider<VaultRoute> {
                    entry<VaultRoute.Gallery> {
                        GalleryRoute(
                            onLock = onLock,
                            imageLoader = imageLoader,
                            onOpenPhoto = navigator::openPhoto,
                            onOpenVideo = navigator::openVideo,
                        )
                    }
                    entry<VaultRoute.Folders> { FoldersRoute(onOpenFolder = navigator::openFolder, onLock = onLock) }
                    // Fixed key: the folder id never enters Navigation 3's saved-state keys (ADR 0017, D1).
                    entry<VaultRoute.FolderContent>(clazzContentKey = { "folder" }) {
                        FolderContentRoute(
                            scope = it.scope,
                            token = it.token,
                            imageLoader = imageLoader,
                            onBack = { navigator.goBack() },
                            onClosed = navigator::closeFolder,
                            onLock = onLock,
                            onOpenPhoto = navigator::openPhoto,
                            onOpenVideo = navigator::openVideo,
                        )
                    }
                    entry<VaultRoute.Settings> {
                        SettingsRoute(onLock = onLock, onOpenLicenses = navigator::openLicenses)
                    }
                    entry<VaultRoute.Licenses> { LicensesRoute(onBack = { navigator.goBack() }) }
                    entry<VaultRoute.Viewer>(clazzContentKey = { "viewer" }) {
                        ViewerRoute(it.initial, it.order, it.scope, onClose = { navigator.goBack() }, onLock = onLock)
                    }
                    // Fixed key: the video ID never enters Navigation 3's saved-state keys (ADR 0016, D4).
                    entry<VaultRoute.Player>(clazzContentKey = { "player" }) {
                        PlayerRoute(it.video, onClose = { navigator.goBack() }, onLock = onLock)
                    }
                },
        )
    }
    ExportStatusHost(exporter)
}
