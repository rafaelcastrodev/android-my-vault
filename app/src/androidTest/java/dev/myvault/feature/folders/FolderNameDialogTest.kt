package dev.myvault.feature.folders

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputSession
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.myvault.core.designsystem.theme.VaultTheme
import dev.myvault.data.media.LibraryAccess
import dev.myvault.data.media.MediaLibrary
import dev.myvault.data.media.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

/**
 * D5 of ADR 0017 on the device: the folder-name field asks the keyboard for no
 * personalized learning and no autocorrection. An outer interceptor records
 * the EditorInfo the platform receives after the dialog's own interceptor.
 */
@RunWith(AndroidJUnit4::class)
class FolderNameDialogTest {
    @get:Rule val compose = createComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @After fun tearDown() = scope.cancel()

    /** No session: the dialog only needs the editor's text state. */
    private object LockedLibrary : MediaLibrary {
        override val sessionStates = MutableStateFlow(SessionState(0, unlocked = false))

        override fun current(): LibraryAccess? = null
    }

    private class Recorder : PlatformTextInputInterceptor {
        val imeOptions = AtomicInteger(-1)
        val inputType = AtomicInteger(-1)

        override suspend fun interceptStartInputMethod(
            request: PlatformTextInputMethodRequest,
            nextHandler: PlatformTextInputSession,
        ): Nothing {
            val recording =
                object : PlatformTextInputMethodRequest {
                    override fun createInputConnection(outAttributes: EditorInfo): InputConnection =
                        request.createInputConnection(outAttributes).also {
                            inputType.set(outAttributes.inputType)
                            imeOptions.set(outAttributes.imeOptions)
                        }
                }
            nextHandler.startInputMethod(recording)
        }
    }

    @Test
    fun theFieldRequestsNoPersonalizedLearningAndNoAutocorrect() {
        val editor = FolderEditor(LockedLibrary, scope, Dispatchers.IO)
        val recorder = Recorder()
        compose.runOnUiThread { editor.startCreate() }
        compose.setContent {
            VaultTheme {
                InterceptPlatformTextInput(recorder) {
                    val dialog by editor.nameDialog.collectAsState()
                    dialog?.let { FolderNameDialog(it, editor::onNameChange, editor::confirmName, editor::dismissName) }
                }
            }
        }
        compose.onNodeWithTag(FolderDialogTags.NAME_FIELD).performTextInput("Pasta")

        compose.waitUntil(10_000) { recorder.imeOptions.get() != -1 }

        val options = recorder.imeOptions.get()
        assertTrue("imeOptions=$options", options and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
        assertEquals(0, recorder.inputType.get() and EditorInfo.TYPE_TEXT_FLAG_AUTO_CORRECT)
        assertEquals("Pasta", editor.nameDialog.value?.text)
    }
}
