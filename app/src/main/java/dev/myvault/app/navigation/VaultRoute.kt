package dev.myvault.app.navigation

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import dev.myvault.R
import dev.myvault.core.designsystem.component.VaultIcons
import dev.myvault.data.video.VideoRef
import dev.myvault.data.viewer.PhotoRef
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.SortOrder

/**
 * Routes reachable while the vault is unlocked. The lock screen is not a route: it is a
 * gate rendered instead of the whole navigation tree (see `VaultApp`).
 *
 * Routes are plain objects held in memory only. The back stack is not persisted across
 * process death because the app always restarts locked.
 */
sealed interface VaultRoute {
    data object Gallery : VaultRoute

    data object Folders : VaultRoute

    data object Settings : VaultRoute

    /** Third-party notices, above Settings (ADR 0019, D4); static text only. */
    data object Licenses : VaultRoute

    /** [scope] limits previous/next to the listing the photo was opened from (ADR 0017, D4). */
    class Viewer(
        val initial: PhotoRef,
        val order: SortOrder,
        val scope: MediaScope = MediaScope.All,
    ) : VaultRoute {
        override fun toString(): String = "Viewer"
    }

    /**
     * One folder or "Sem pasta", above Pastas (ADR 0017, D1). Only the scope
     * (the folder id) is kept, in memory; the name is read by the entry's
     * ViewModel. [token] tells two openings apart without any private data.
     */
    class FolderContent(
        val scope: MediaScope,
        val token: Long,
    ) : VaultRoute {
        init {
            require(scope != MediaScope.All) { "A folder route needs a folder or the unfiled scope" }
        }

        override fun toString(): String = "FolderContent"
    }

    /** One video, opened from the gallery (ADR 0016, D4); no previous/next. */
    class Player(
        val video: VideoRef,
    ) : VaultRoute {
        override fun toString(): String = "Player"
    }
}

/** Destinations shown in the navigation bar/rail, in display order. */
enum class TopLevelDestination(
    val route: VaultRoute,
    @param:StringRes val label: Int,
    @param:DrawableRes val icon: Int,
    @param:DrawableRes val selectedIcon: Int,
) {
    GALLERY(VaultRoute.Gallery, R.string.nav_gallery, VaultIcons.Gallery, VaultIcons.GalleryFilled),
    FOLDERS(VaultRoute.Folders, R.string.nav_folders, VaultIcons.Folder, VaultIcons.FolderFilled),
    SETTINGS(VaultRoute.Settings, R.string.nav_settings, VaultIcons.Settings, VaultIcons.SettingsFilled),
    ;

    companion object {
        val START: TopLevelDestination = GALLERY

        fun of(route: VaultRoute): TopLevelDestination? = entries.firstOrNull { it.route == route }
    }
}
