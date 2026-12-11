package io.github.jackwener.dsh.feature.extensions

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.extensions.BetaAccess

@Composable
internal fun BetaNotice(beta: BetaAccess, showWelcome: Boolean = true): Boolean {
    if (!beta.included) return false
    val warning by beta.warning.collectAsStateWithLifecycle()
    val version by beta.welcomeVersion.collectAsStateWithLifecycle()
    val inactive by beta.inactive.collectAsStateWithLifecycle()
    val item = warning
    if (item != null) {
        val acknowledge = { beta.acknowledgeWarning(item) }
        DDialog(acknowledge, stringResource(if (item.revoked) R.string.beta_revoked_title else R.string.beta_blocked_title), buttons = {
            DButton(stringResource(R.string.beta_confirm), acknowledge)
        }) {
            Text(stringResource(if (item.revoked) R.string.beta_revoked_body else R.string.beta_blocked_body), style = DshType.s14)
        }
        return true
    }
    if (!showWelcome || inactive || version >= BuildConfig.VERSION_CODE) return false
    DDialog({}, stringResource(R.string.beta_notice_title), buttons = {
        DButton(stringResource(R.string.beta_notice_continue), beta::acknowledgeWelcome)
    }) {
        Text(stringResource(R.string.beta_notice_intro, BuildConfig.BETA_MODEL_NAME), style = DshType.s14)
        Text(stringResource(R.string.beta_notice_rules_title), style = DshType.s14m)
        Text(stringResource(R.string.beta_notice_rules), style = DshType.s14)
        Text(stringResource(R.string.beta_notice_privacy), style = DshType.xs13)
    }
    return true
}
