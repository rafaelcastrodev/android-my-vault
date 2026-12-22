package dev.myvault.feature.settings

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.annotation.RawRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import dev.myvault.R
import dev.myvault.core.designsystem.component.LoadingState
import dev.myvault.core.designsystem.component.VaultIcons
import dev.myvault.core.designsystem.component.VaultTopBar
import dev.myvault.core.designsystem.component.VaultTopBarAction
import dev.myvault.core.designsystem.theme.VaultTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

object LicensesTags {
    const val SCREEN = "licenses_screen"
    const val BACK = "licenses_back"
    const val COMPONENTS = "licenses_components"
    const val APACHE = "licenses_apache"
    const val SQLCIPHER = "licenses_sqlcipher"
}

/** The three static texts of the screen (ADR 0019, D4). */
private class LicenseTexts(
    val components: String,
    val apache: String,
    val sqlcipher: String,
)

private sealed interface LicensesState {
    data object Loading : LicensesState

    class Ready(
        val texts: LicenseTexts,
    ) : LicensesState

    data object Failed : LicensesState
}

/**
 * Third-party notices (ADR 0019, D4): the component list, the Apache License
 * 2.0 and the SQLCipher Community Edition license, read from `res/raw` in IO.
 * The list is the same file the build checks against the release classpath.
 */
@Composable
fun LicensesRoute(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val resources = LocalResources.current
    val state by produceState<LicensesState>(LicensesState.Loading, resources) {
        value =
            try {
                withContext(Dispatchers.IO) {
                    LicensesState.Ready(
                        LicenseTexts(
                            components = componentList(resources.readRaw(R.raw.third_party_components)),
                            apache = resources.readRaw(R.raw.license_apache_2_0),
                            sqlcipher = resources.readRaw(R.raw.license_sqlcipher),
                        ),
                    )
                }
            } catch (_: IOException) {
                LicensesState.Failed
            } catch (_: Resources.NotFoundException) {
                LicensesState.Failed
            }
    }
    Scaffold(
        modifier = Modifier.testTag(LicensesTags.SCREEN),
        topBar = {
            VaultTopBar(
                title = stringResource(R.string.licenses_title),
                navigationIcon = {
                    VaultTopBarAction(
                        icon = VaultIcons.ArrowBack,
                        contentDescription = stringResource(R.string.licenses_back),
                        onClick = onBack,
                        modifier = Modifier.testTag(LicensesTags.BACK),
                    )
                },
            )
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            when (val current = state) {
                LicensesState.Loading -> {
                    LoadingState()
                }

                LicensesState.Failed -> {
                    Text(
                        text = stringResource(R.string.licenses_error),
                        modifier = Modifier.padding(VaultTheme.spacing.medium),
                    )
                }

                is LicensesState.Ready -> {
                    LazyColumn(modifier = Modifier.widthIn(max = VaultTheme.spacing.contentMaxWidth)) {
                        item { Heading(stringResource(R.string.licenses_components)) }
                        item { Body(current.texts.components, LicensesTags.COMPONENTS) }
                        item { Heading(stringResource(R.string.licenses_sqlcipher)) }
                        item { Body(current.texts.sqlcipher, LicensesTags.SQLCIPHER) }
                        item { Heading(stringResource(R.string.licenses_apache)) }
                        item { Body(current.texts.apache, LicensesTags.APACHE) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Heading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier =
            Modifier
                .padding(horizontal = VaultTheme.spacing.medium, vertical = VaultTheme.spacing.small)
                .semantics { heading() },
    )
}

@Composable
private fun Body(
    text: String,
    tag: String,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
        modifier = Modifier.padding(horizontal = VaultTheme.spacing.medium).testTag(tag),
    )
}

/** The component list without its `#` header, which is addressed to the build check. */
internal fun componentList(raw: String): String =
    raw
        .lineSequence()
        .filter { it.isNotBlank() && !it.startsWith("#") }
        .joinToString("\n")

private fun Resources.readRaw(
    @RawRes id: Int,
): String = openRawResource(id).bufferedReader(Charsets.UTF_8).use { it.readText() }
