package im.ixz.mirecorderextender.ui

import android.text.format.DateFormat
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import im.ixz.mirecorderextender.R
import im.ixz.mirecorderextender.compat.recorder.RecorderIssue
import java.util.Date

@Composable
internal fun HealthCard(health: Health, recheckEnabled: Boolean, onRecheck: () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val summary = if (health.stale) Summary.HISTORY else health.summary
    val warning = summary != Summary.READY && summary != Summary.CHECKING &&
        summary != Summary.EMPTY && summary != Summary.HISTORY
    val night = isSystemInDarkTheme()
    val tint = when {
        summary == Summary.READY -> if (night) Color(0xFF57DEA1) else Color(0xFF13774B)
        warning -> if (night) Color(0xFFFFBD55) else Color(0xFF955600)
        else -> colors.onSurfaceVariant
    }
    val state = stringResource(if (expanded) R.string.expanded else R.string.collapsed)
    Surface(shape = card, color = colors.surface) {
        Column {
            FlowRow(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded = !expanded }
                    .semantics { stateDescription = state }.heightIn(min = 68.dp).padding(16.dp, 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusIcon(tint, warning, summary == Summary.READY)
                    Text(stringResource(summary.label()), Modifier.padding(start = 10.dp, end = 6.dp),
                        fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.details), color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium)
                    Chevron(expanded)
                }
            }
            if (warning) health.help()?.let {
                Text(it, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                    style = MaterialTheme.typography.bodyMedium, color = tint)
            }
            if (expanded) {
                val lsposed = health.lsposed
                Detail(R.string.lsposed, lsposed.label())
                Detail(R.string.recorder, if (lsposed == LsposedStatus.CHECKING) R.string.checking else health.recorder.label())
                Detail(R.string.system_scope, if (lsposed == LsposedStatus.SYSTEM_SCOPE ||
                    lsposed == LsposedStatus.BOTH_SCOPES) R.string.unchecked else health.framework.label())
                Detail(R.string.audio_scope, if (lsposed == LsposedStatus.AUDIO_SCOPE ||
                    lsposed == LsposedStatus.BOTH_SCOPES) R.string.unchecked else health.audio.label())
                health.checkedAtMillis?.let {
                    val time = DateFormat.getTimeFormat(LocalContext.current).format(Date(it))
                    Text(stringResource(R.string.checked_at, time), Modifier.padding(16.dp, 8.dp),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
            if (expanded || warning || summary == Summary.HISTORY) {
                InsetDivider()
                TextButton(
                    onClick = onRecheck, modifier = Modifier.fillMaxWidth(),
                    enabled = recheckEnabled && summary != Summary.CHECKING,
                ) {
                    Text(stringResource(R.string.recheck))
                }
            }
        }
    }
}

@Composable
private fun StatusIcon(tint: Color, warning: Boolean, ready: Boolean) {
    Box(Modifier.size(26.dp).background(tint.copy(alpha = .1f), CircleShape),
        contentAlignment = Alignment.Center) {
        if (warning) {
            Canvas(Modifier.size(16.dp)) {
                drawLine(tint, Offset(center.x, 2.dp.toPx()), Offset(center.x, 9.dp.toPx()),
                    2.dp.toPx(), StrokeCap.Round)
                drawCircle(tint, 1.25.dp.toPx(), Offset(center.x, 13.dp.toPx()))
            }
        } else if (ready) {
            Canvas(Modifier.size(14.dp)) {
                val joint = Offset(size.width * .36f, size.height * .8f)
                drawLine(tint, Offset(0f, center.y), joint, 2.dp.toPx(), StrokeCap.Round)
                drawLine(tint, joint, Offset(size.width, size.height * .16f), 2.dp.toPx(), StrokeCap.Round)
            }
        } else {
            Box(Modifier.size(6.dp).background(tint, CircleShape))
        }
    }
}

@Composable
internal fun Chevron(expanded: Boolean = false) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .7f)
    Canvas(Modifier.padding(start = 7.dp).size(14.dp).rotate(if (expanded) 90f else 0f)) {
        val joint = Offset(10.dp.toPx(), center.y)
        drawLine(tint, Offset(5.dp.toPx(), 2.dp.toPx()), joint, 1.8.dp.toPx(), StrokeCap.Round)
        drawLine(tint, joint, Offset(5.dp.toPx(), 12.dp.toPx()), 1.8.dp.toPx(), StrokeCap.Round)
    }
}

@Composable
internal fun InsetDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .08f))
}

@Composable
private fun Detail(@StringRes name: Int, @StringRes value: Int) {
    InsetDivider()
    FlowRow(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.Center,
    ) {
        Text(stringResource(name), Modifier.padding(end = 8.dp), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(value), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End)
    }
}

@Composable
private fun Health.help(): String? = when (remedy) {
    Remedy.NONE, Remedy.ADD_APP -> null
    Remedy.PRIMARY_USER -> stringResource(R.string.not_primary)
    Remedy.CONNECT -> stringResource(R.string.connect_help)
    Remedy.UPDATE_FRAMEWORK -> stringResource(R.string.update_framework)
    Remedy.BOTH_SCOPES -> stringResource(R.string.both_scopes)
    Remedy.SYSTEM_SCOPE -> stringResource(R.string.scope_help, stringResource(R.string.system_scope))
    Remedy.AUDIO_SCOPE -> stringResource(R.string.scope_help, stringResource(R.string.audio_scope))
    Remedy.REBIND -> stringResource(R.string.reconnect)
    Remedy.CONFIG -> stringResource(R.string.check_config)
    Remedy.INSTALL_RECORDER -> stringResource(R.string.install_recorder)
    Remedy.ENABLE_RECORDER -> stringResource(R.string.enable_recorder)
    Remedy.CHECK_COMPONENTS -> stringResource(R.string.check_components, stringResource(recorder.label()))
    Remedy.UNSUPPORTED -> stringResource(R.string.unsupported_help)
    Remedy.REVIEW_APPS -> stringResource(R.string.review_apps)
    Remedy.OPEN_SETTINGS -> stringResource(R.string.list_help)
    Remedy.RESTART -> stringResource(R.string.restart_help, stringResource(hostName(HostStatus.OUTDATED)))
    Remedy.RECHECK -> when {
        lsposed == LsposedStatus.UNKNOWN -> stringResource(R.string.connection_unknown)
        recorder != null -> stringResource(R.string.recorder_unknown)
        else -> {
            val issue = listOf(framework, audio).firstOrNull { it != HostStatus.READY && it != HostStatus.NOT_CHECKED }
            if (issue == null) stringResource(R.string.retry_help)
            else stringResource(R.string.host_help, stringResource(hostName(issue)), stringResource(issue.label()))
        }
    }
}

private fun Health.hostName(issue: HostStatus) = when {
    framework == issue && audio == issue -> R.string.both_hosts
    framework == issue -> R.string.system_scope
    else -> R.string.audio_scope
}

private fun Summary.label() = when (this) {
    Summary.CHECKING -> R.string.checking
    Summary.SETUP -> R.string.setup
    Summary.RECORDER_UNAVAILABLE -> R.string.recorder_unavailable
    Summary.UNSUPPORTED -> R.string.unsupported
    Summary.EMPTY -> R.string.waiting
    Summary.INVALID_APPS -> R.string.invalid_apps
    Summary.UNCONFIRMED -> R.string.unconfirmed
    Summary.NO_COMMON -> R.string.no_common
    Summary.READY -> R.string.ready
    Summary.HISTORY -> R.string.history
}

private fun LsposedStatus.label() = when (this) {
    LsposedStatus.CHECKING -> R.string.checking
    LsposedStatus.DISCONNECTED -> R.string.offline
    LsposedStatus.INCOMPATIBLE -> R.string.incompatible
    LsposedStatus.BOTH_SCOPES, LsposedStatus.SYSTEM_SCOPE, LsposedStatus.AUDIO_SCOPE -> R.string.missing_scope
    LsposedStatus.REBIND -> R.string.needs_rebind
    LsposedStatus.CONFIG -> R.string.config_invalid
    LsposedStatus.PASSED -> R.string.online
    LsposedStatus.UNKNOWN -> R.string.unknown
}

private fun RecorderIssue?.label() = when (this) {
    null -> R.string.passed
    RecorderIssue.UNKNOWN, RecorderIssue.ENABLED_UNKNOWN, RecorderIssue.ENTRY_UNKNOWN -> R.string.unknown
    RecorderIssue.MISSING -> R.string.not_installed
    RecorderIssue.DISABLED -> R.string.disabled
    RecorderIssue.ENTRY -> R.string.entry_failed
    RecorderIssue.SERVICE -> R.string.service_failed
    RecorderIssue.PROVIDER -> R.string.provider_failed
}

private fun HostStatus.label() = when (this) {
    HostStatus.NOT_CHECKED -> R.string.not_checked
    HostStatus.CHECKING -> R.string.checking
    HostStatus.UNSUPPORTED -> R.string.unsupported
    HostStatus.ABSENT -> R.string.absent
    HostStatus.ERROR -> R.string.unknown
    HostStatus.OUTDATED -> R.string.outdated
    HostStatus.CONFIG_MISMATCH -> R.string.mismatch
    HostStatus.NOT_READY -> R.string.not_ready
    HostStatus.LIST_UNKNOWN -> R.string.list_unknown
    HostStatus.READY -> R.string.host_ready
}
