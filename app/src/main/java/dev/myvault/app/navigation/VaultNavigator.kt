package dev.myvault.app.navigation

import dev.myvault.data.viewer.PhotoRef
import dev.myvault.domain.model.SortOrder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Owns the back stack rendered by Navigation 3.
 *
 * Top-level policy: the start destination ([TopLevelDestination.START]) is always the root.
 * Selecting another top-level destination replaces everything above the root, so system back
 * from any tab returns to the gallery and back from the gallery leaves the app.
 */
class VaultNavigator {
    private val startRoute: VaultRoute = TopLevelDestination.START.route
    private val mutableBackStack = MutableStateFlow(listOf(startRoute))

    val backStack: StateFlow<List<VaultRoute>> = mutableBackStack.asStateFlow()

    /** Top-level destination that owns the route currently on top of the stack. */
    val currentTopLevel: TopLevelDestination
        get() = currentTopLevelOf(mutableBackStack.value)

    fun openPhoto(
        ref: PhotoRef,
        order: SortOrder,
    ) {
        if (mutableBackStack.value.last() is VaultRoute.Viewer) return
        mutableBackStack.value = mutableBackStack.value + VaultRoute.Viewer(ref, order)
    }

    fun selectTopLevel(destination: TopLevelDestination) {
        mutableBackStack.value =
            if (destination.route == startRoute) {
                listOf(startRoute)
            } else {
                listOf(startRoute, destination.route)
            }
    }

    /** Pops the top route. Returns false when only the root is left (the system handles back). */
    fun goBack(): Boolean {
        val stack = mutableBackStack.value
        if (stack.size <= 1) return false
        mutableBackStack.value = stack.dropLast(1)
        return true
    }

    /** Discards every route above the root; used whenever the vault locks or unlocks. */
    fun reset() {
        mutableBackStack.value = listOf(startRoute)
    }

    companion object {
        fun currentTopLevelOf(backStack: List<VaultRoute>): TopLevelDestination =
            backStack.asReversed().firstNotNullOfOrNull(TopLevelDestination::of)
                ?: TopLevelDestination.START
    }
}
