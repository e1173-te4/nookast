package ru.e1173.nookast.ui

import android.os.Build
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.e1173.nookast.BuildConfig
import ru.e1173.nookast.R
import ru.e1173.nookast.data.local.SyncDatabase
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.NookNavRow
import ru.e1173.nookast.designsystem.NookRowFact
import ru.e1173.nookast.designsystem.NookSettingRow
import ru.e1173.nookast.designsystem.NookSettingsGroup
import ru.e1173.nookast.designsystem.NookType

/** Settings → About (DEC-105): the version and its updates, diagnostics, the rarely needed facts. */
@Composable
internal fun AboutSettings(onOpen: (SettingsSubpage) -> Unit) {
    val news by rememberVersionNews()
    NookSettingsGroup {
        UpdateStatusRows()
        if (news != null) NookNavRow(stringResource(R.string.update_whats_new), { onOpen(SettingsSubpage.NEWS) })
        UpdateModeRow()
    }
    AboutLinks(onOpen)
}

@Composable
internal fun AboutLinks(onOpen: (SettingsSubpage) -> Unit) {
    NookSettingsGroup {
        NookNavRow(
            stringResource(R.string.settings_diagnostics_title),
            { onOpen(SettingsSubpage.DIAGNOSTICS) },
            description = stringResource(R.string.settings_diagnostics_section_description),
        )
    }
    NookSettingsGroup(label = stringResource(R.string.about_details)) {
        NookNavRow(stringResource(R.string.about_build_and_device), { onOpen(SettingsSubpage.BUILD) })
        NookNavRow(stringResource(R.string.licenses_title), { onOpen(SettingsSubpage.LICENCES) })
    }
}

/** What the offered version brings, or the installed one when nothing is offered. */
@Composable
internal fun NewsSettings() {
    val news by rememberVersionNews()
    news?.let { (version, text) ->
        NookSettingsGroup(label = stringResource(R.string.about_app_version, version)) {
            Text(text, Modifier.padding(horizontal = 16.dp, vertical = 12.dp), style = NookType.body, color = LocalNookastColors.current.textPrimary)
        }
    }
}

/**
 * Which build runs where (user, 27.10.2026): the facts a bug report from the phone, the Fold or the car needs.
 * The server is named by its host only.
 */
@Composable
internal fun BuildSettings(serverUrl: String) {
    val configuration = LocalConfiguration.current
    val context = LocalContext.current
    // The version the sync last read from the server (user, 11.11.2026).
    val serverVersion by produceState("—") {
        value = withContext(Dispatchers.IO) {
            SyncDatabase.open(context).syncV8Dao().serverSettings()?.serverVersion?.trim()?.removePrefix("v")?.takeIf(String::isNotBlank)
        } ?: "—"
    }
    val type = stringResource(if (BuildConfig.BUILD_TYPE == "debug") R.string.about_build_debug else R.string.about_build_release)
    NookSettingsGroup {
        Fact(R.string.about_delivery, BuildConfig.DELIVERY)
        Fact(R.string.about_version, BuildConfig.VERSION_NAME)
        // The commit the build came from (plan 8.3), marked when the tree had uncommitted changes.
        Fact(R.string.about_commit, if (BuildConfig.GIT_DIRTY) stringResource(R.string.about_commit_dirty, BuildConfig.GIT_SHA) else BuildConfig.GIT_SHA)
        Fact(R.string.about_build, stringResource(R.string.about_build_value, BuildConfig.VERSION_CODE, type))
        Fact(R.string.about_android, stringResource(R.string.about_android_value, Build.VERSION.RELEASE, Build.VERSION.SDK_INT))
        Fact(R.string.about_device, "${Build.MANUFACTURER} ${Build.MODEL}")
        Fact(R.string.about_screen, stringResource(R.string.about_screen_value, configuration.screenWidthDp, configuration.screenHeightDp, configuration.densityDpi))
        Fact(R.string.about_server, runCatching { serverUrl.toUri().host }.getOrNull() ?: "—")
        Fact(R.string.about_server_version, serverVersion)
    }
}

@Composable
private fun Fact(title: Int, value: String) {
    NookSettingRow(stringResource(title), null) { NookRowFact(value) }
}
