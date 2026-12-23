package dev.myvault

import android.Manifest
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SecurityPostureTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun requestedPermissions(): List<String> {
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        return info.requestedPermissions.orEmpty().toList()
    }

    @Test
    fun internetPermissionIsNotRequested() {
        assertTrue(Manifest.permission.INTERNET !in requestedPermissions())
        assertEquals(
            PackageManager.PERMISSION_DENIED,
            context.checkSelfPermission(Manifest.permission.INTERNET),
        )
    }

    @Test
    fun broadStoragePermissionsAreNotRequested() {
        val broad =
            setOf(
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
                Manifest.permission.MANAGE_EXTERNAL_STORAGE,
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
            )
        assertTrue(requestedPermissions().none { it in broad })
    }

    /** Declared by media3-common/media3-exoplayer and removed in the app manifest (ADR 0016, D2). */
    @Test
    fun media3NetworkAndWakeLockPermissionsAreRemoved() {
        val requested = requestedPermissions()
        assertTrue(Manifest.permission.ACCESS_NETWORK_STATE !in requested)
        assertTrue(Manifest.permission.WAKE_LOCK !in requested)
        assertEquals(
            PackageManager.PERMISSION_DENIED,
            context.checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE),
        )
        assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.WAKE_LOCK))
    }

    /** ADR 0019, D6: normal permission behind Window.setHideOverlayWindows; unknown to Android 11 (ADR 0023). */
    @Test
    fun hideOverlayWindowsIsRequestedAndGranted() {
        assertTrue(Manifest.permission.HIDE_OVERLAY_WINDOWS in requestedPermissions())
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        assertEquals(
            PackageManager.PERMISSION_GRANTED,
            context.checkSelfPermission(Manifest.permission.HIDE_OVERLAY_WINDOWS),
        )
    }

    /** The whole allowlist of the build check (ADR 0001, ADR 0009, ADR 0019). */
    @Test
    fun onlyAllowlistedPermissionsAreRequested() {
        val allowed =
            setOf(
                Manifest.permission.USE_BIOMETRIC,
                Manifest.permission.HIDE_OVERLAY_WINDOWS,
                "${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
            )
        assertEquals(emptyList<String>(), requestedPermissions().filter { it !in allowed })
    }

    @Test
    fun backupIsDisabled() {
        assertEquals(0, context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
    }
}
