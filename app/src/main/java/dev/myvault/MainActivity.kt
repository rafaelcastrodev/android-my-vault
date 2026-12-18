package dev.myvault

import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.myvault.app.VaultApp
import dev.myvault.core.session.VaultAccess

class MainActivity : ComponentActivity() {
    private val vaultAccess: VaultAccess get() = (application as VaultApplication).container.vaultAccess

    override fun onCreate(savedInstanceState: Bundle?) {
        // Every screen of the single activity is sensitive (ADR 0009, D1): no screenshots,
        // screen recording or recents thumbnail.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        setRecentsScreenshotEnabled(false)
        super.onCreate(savedInstanceState)
        // The UI is always dark, so system bar icons stay light regardless of the system theme.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        // The application's image loader (ADR 0013, D1), handed down explicitly to the screens.
        val imageLoader = (application as VaultApplication).container.images.imageLoader
        setContent { VaultApp(imageLoader) }
    }

    override fun onStart() {
        super.onStart()
        vaultAccess.onForeground()
    }

    override fun onStop() {
        // D2: lock as soon as the activity is no longer visible, except across a
        // configuration change (rotation), where it is recreated immediately.
        if (!isChangingConfigurations) vaultAccess.lock()
        super.onStop()
    }
}
