package dev.myvault.feature.export

import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.myvault.core.designsystem.theme.VaultTheme
import dev.myvault.data.media.ExportFailure
import dev.myvault.data.media.ExportPhase
import dev.myvault.data.media.ExportRemoval
import dev.myvault.data.media.ExportReport
import dev.myvault.data.media.ExportState
import dev.myvault.data.media.ExportStop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The export dialogs alone (ADR 0021): screen kept on, FLAG_SECURE, and the text of each outcome. */
@RunWith(AndroidJUnit4::class)
class ExportDialogsTest {
    @get:Rule val compose = createComposeRule()

    private fun View.keepsScreenOn(): Boolean =
        keepScreenOn || (this is ViewGroup && (0 until childCount).any { getChildAt(it).keepsScreenOn() })

    private fun screenKeptOn(): Boolean =
        compose.runOnUiThread { WindowInspector.getGlobalWindowViews().any { it.keepsScreenOn() } }

    private fun assertText(text: String) = compose.onNode(hasText(text)).assertExists()

    @Test
    fun theProgressKeepsTheScreenOnInASecureWindowAndStopsOfferingCancel() {
        var state by mutableStateOf<ExportState.Running?>(ExportState.Running(ExportPhase.COPYING, 1, 4, 1, 3))
        compose.setContent { VaultTheme { state?.let { ExportProgressDialog(it) {} } } }
        compose.onNodeWithTag(ExportTags.PROGRESS).assertExists()
        assertText("Mídia 2 de 3")
        assertText("25%")
        compose.onNodeWithTag(ExportTags.CANCEL).assertIsEnabled()
        assertTrue(screenKeptOn())
        compose.runOnUiThread {
            val secure =
                WindowInspector.getGlobalWindowViews().count {
                    val flags = (it.layoutParams as WindowManager.LayoutParams).flags
                    flags and WindowManager.LayoutParams.FLAG_SECURE != 0
                }
            assertEquals(1, secure)
        }

        state = state?.copy(phase = ExportPhase.REMOVING, cancellable = false)
        compose.waitForIdle()
        assertText("Removendo do Vault…")
        compose.onNodeWithTag(ExportTags.CANCEL).assertIsNotEnabled()

        state = null
        compose.waitForIdle()
        assertTrue(!screenKeptOn())
    }

    @Test
    fun theResultSaysWhatWasExportedWhyNotAndWhatHappenedInTheVault() {
        var report by mutableStateOf(
            ExportReport(
                requested = 5,
                exported = 3,
                failures = mapOf(ExportFailure.UNREADABLE to 1, ExportFailure.STORAGE_FULL to 1),
                stop = null,
                removal = ExportRemoval.Done(2, unconfirmed = 1, filesPending = true),
            ),
        )
        compose.setContent { VaultTheme { ExportResultDialog(report) {} } }
        assertText("Exportação concluída com falhas")
        assertText("3 mídias exportadas para a pasta Exportados da galeria.")
        assertText("1 não exportada: a cópia no Vault não pôde ser lida.")
        assertText("1 não exportada: não há espaço livre suficiente no aparelho.")
        assertText("2 mídias removidas do Vault.")
        assertText("1 mídia continua no Vault: a cópia na galeria não foi confirmada.")
        assertText("Alguns arquivos do Vault serão apagados depois.")

        report = ExportReport(4, 1, emptyMap(), ExportStop.LOCKED, ExportRemoval.Interrupted)
        compose.waitForIdle()
        assertText("Exportação interrompida")
        assertText("1 mídia exportada para a pasta Exportados da galeria.")
        assertText("3 não exportadas: o Vault foi bloqueado.")
        assertText("Nada foi removido do Vault.")

        report = ExportReport(1, 1, emptyMap(), null, ExportRemoval.ImportBusy)
        compose.waitForIdle()
        assertText("Exportação concluída")
        compose.onNode(hasText("As cópias já estão na galeria.", substring = true)).assertExists()

        report = ExportReport(1, 0, mapOf(ExportFailure.UNSUPPORTED_TYPE to 1), null, ExportRemoval.NotRequested)
        compose.waitForIdle()
        assertText("Nada foi exportado")
    }
}
