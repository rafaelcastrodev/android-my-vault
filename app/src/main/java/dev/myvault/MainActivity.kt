package dev.myvault

import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.myvault.app.VaultApp
import dev.myvault.core.session.VaultAccess

class MainActivity : ComponentActivity() {
    private val container get() = (application as VaultApplication).container
    private val vaultAccess: VaultAccess get() = container.vaultAccess

    override fun onCreate(savedInstanceState: Bundle?) {
        // Every screen of the single activity is sensitive (ADR 0009, D1): no screenshots,
        // screen recording or recents thumbnail. Below API 33 only FLAG_SECURE covers the
        // thumbnail (ADR 0023).
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setRecentsScreenshotEnabled(false)
        // Non-system overlays (other apps' floating windows) are hidden while this window is
        // visible (ADR 0019, D6); requires HIDE_OVERLAY_WINDOWS, a normal permission. Android 11
        // has no equivalent (ADR 0023).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) window.setHideOverlayWindows(true)
        super.onCreate(savedInstanceState)
        // The UI is always dark, so system bar icons stay light regardless of the system theme.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        // The application's image loader (ADR 0013, D1), handed down explicitly to the screens.
        val imageLoader = (application as VaultApplication).container.images.imageLoader
        val exporter = container.exporter
        setContent { VaultApp(imageLoader, exporter) }
    }

    override fun onStart() {
        // ADR 0019, D1: an expired grace period locks before anything is drawn or collected.
        container.autoLock.onStart()
        super.onStart()
        vaultAccess.onForeground()
    }

    override fun onStop() {
        // ADR 0019, D1 (replaces ADR 0009 D2): lock now ("Imediatamente" or screen off) or start
        // the grace period; nothing happens across a configuration change (rotation).
        if (!isChangingConfigurations) {
            container.autoLock.onStop(interactive = getSystemService(PowerManager::class.java).isInteractive)
        }
        super.onStop()
    }
}
