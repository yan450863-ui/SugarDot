package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.ExpandBody
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.RetryReason
import io.github.jackwener.dsh.core.session.LlmRetry

@Composable
internal fun reconnectTitle(retry: LlmRetry) =
    if (retry.maxRetries == null) stringResource(R.string.llm_reconnect_attempt, retry.attempt)
    else stringResource(R.string.llm_reconnect_progress, retry.attempt, retry.maxRetries)

@Composable
internal fun ReconnectNotice(b: Block.Notice, onDisclosure: () -> Unit) {
    val retry = b.retry ?: return
    var open by rememberSaveable(b.key) { mutableStateOf(false) }
    val title = reconnectTitle(retry)
    Column {
        SugarActivityRow(SugarActivity.Context, title, icon = R.drawable.dsw_globe_outline, expanded = open,
            onToggle = { onDisclosure(); open = !open })
        ExpandBody(open, animate = false) {
            val reason = when (retry.reason) {
                RetryReason.Network -> R.string.llm_reconnect_network
                RetryReason.Timeout -> R.string.llm_reconnect_timeout
                RetryReason.RateLimit -> R.string.llm_reconnect_rate_limit
                RetryReason.Server -> R.string.llm_reconnect_server
                RetryReason.Quota -> R.string.llm_reconnect_quota
                RetryReason.Response -> R.string.llm_reconnect_response
                RetryReason.Unknown -> R.string.llm_reconnect_unknown
            }
            Text(stringResource(reason), Modifier.padding(start = 24.dp, bottom = 4.dp),
                style = DshType.xs13, color = ChatPalette.processInk)
        }
    }
}
