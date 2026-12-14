package im.ixz.mirecorderextender.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import im.ixz.mirecorderextender.R
import im.ixz.mirecorderextender.config.ConnectionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val Night = darkColorScheme(
    background = Color(0xFF000000), surface = Color(0xFF1D1D20), onSurface = Color(0xFFF5F5F7),
    primary = Color(0xFF8EB5FF), onPrimary = Color(0xFF002752), onSurfaceVariant = Color(0xFFB2B3BC),
)
private val Day = lightColorScheme(
    background = Color(0xFFF5F5F7), surface = Color.White, onSurface = Color(0xFF18191D),
    primary = Color(0xFF1465EE), onSurfaceVariant = Color(0xFF646771),
)
private val colors @Composable get() = MaterialTheme.colorScheme
private val fonts @Composable get() = MaterialTheme.typography
private val card = RoundedCornerShape(22.dp)

@Composable
fun AppsScreen(state: AppsState, onAction: (AppsAction) -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Night else Day) {
        BackHandler(state.browsing) { onAction(AppsAction.Cancel) }
        Surface(color = colors.background, contentColor = colors.onSurface) {
            Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 620.dp).fillMaxSize().padding(horizontal = 18.dp)) {
                    if (state.browsing) Browser(state, onAction) else Home(state, onAction)
                }
            }
        }
        state.edit?.let { Confirmation(it, onAction) }
    }
}

@Composable
private fun Home(state: AppsState, onAction: (AppsAction) -> Unit) {
    val catalog = state.catalog
    val apps = remember(catalog, state.connection.snapshot) { catalog?.selected(state.connection.snapshot).orEmpty() }
    val list = rememberLazyListState()
    LaunchedEffect(state.notice, state.saving) {
        if (state.notice != null || state.saving) list.scrollToItem(0)
    }
    LazyColumn(state = list, contentPadding = PaddingValues(top = 24.dp, bottom = 24.dp)) {
        item {
            Row(Modifier.padding(start = 4.dp, bottom = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(R.drawable.ic_launcher), null, Modifier.size(52.dp))
                Column(Modifier.padding(start = 14.dp)) {
                    Text(stringResource(R.string.app_name), fontSize = 24.sp, lineHeight = 30.sp,
                        fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp)
                    Caption(R.string.subtitle)
                }
            }
            val message = when (state.notice) {
                Notice.ADDED -> R.string.saved_add
                Notice.REMOVED -> R.string.saved_remove
                Notice.FAILED -> R.string.save_failed
                Notice.CHANGED -> R.string.changed
                null -> if (state.saving) R.string.saving else null
            }
            if (message != null) {
                val error = state.notice == Notice.FAILED || state.notice == Notice.CHANGED
                Text(stringResource(message), color = if (error) colors.error else colors.primary)
                if (state.notice == Notice.REMOVED) Caption(R.string.disable_now)
                Spacer(Modifier.height(16.dp))
            }
            if (catalog?.primaryUser == false) {
                Text(stringResource(R.string.not_primary))
                return@item
            }
            ConnectionCard(state.connection, catalog)
            Row(
                Modifier.fillMaxWidth().padding(start = 6.dp, top = 20.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.selected_apps), Modifier.weight(1f), style = fonts.titleMedium)
                Button(onClick = { onAction(AppsAction.Browse) }, enabled = !state.saving) {
                    val plus = LocalContentColor.current
                    Canvas(Modifier.size(16.dp)) {
                        drawLine(plus, Offset(0f, center.y), Offset(size.width, center.y), 2.dp.toPx(), StrokeCap.Round)
                        drawLine(plus, Offset(center.x, 0f), Offset(center.x, size.height), 2.dp.toPx(), StrokeCap.Round)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.add))
                }
            }
        }
        if (catalog?.primaryUser == false) return@LazyColumn
        if (apps.isEmpty()) item {
            Column(Modifier.fillMaxWidth().background(colors.surface, card).padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                val tint = colors.primary
                Canvas(Modifier.size(60.dp).background(tint.copy(alpha = 0.09f), CircleShape)) {
                    listOf(4, 9, 16, 6, 12, 8, 3).forEachIndexed { index, half ->
                        val x = center.x + ((index - 3) * 6).dp.toPx()
                        val h = half.dp.toPx()
                        drawLine(tint, Offset(x, center.y - h), Offset(x, center.y + h), 3.dp.toPx(), StrokeCap.Round)
                    }
                }
                Spacer(Modifier.height(12.dp))
                val message = when {
                    catalog == null -> R.string.loading
                    state.connection.writable -> R.string.empty
                    else -> R.string.unavailable
                }
                Text(stringResource(message),
                    style = fonts.titleMedium, textAlign = TextAlign.Center)
            }
        }
        items(apps, key = { it.candidate.token }) { selected ->
            val status = when (selected.status) {
                AppStatus.MISSING -> R.string.missing
                AppStatus.DISABLED -> R.string.disabled
                AppStatus.SYSTEM -> R.string.system_app
                AppStatus.NATIVE -> R.string.native_app
                AppStatus.UNVERIFIED -> R.string.identity_unknown
                AppStatus.REINSTALLED -> R.string.reinstalled
                AppStatus.PENDING -> if (selected.row.packageName == "com.larksuite.suite") R.string.untested
                    else R.string.pending
            }
            AppItem(selected.row, status) {
                TextButton(
                    onClick = { onAction(AppsAction.Remove(selected)) },
                    enabled = state.writable,
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.error),
                ) {
                    Text(stringResource(R.string.remove))
                }
            }
        }
        item { Caption(R.string.add_hint, Modifier.padding(8.dp, 12.dp)) }
    }
}

@Composable
private fun Caption(@StringRes text: Int, modifier: Modifier = Modifier) {
    Text(stringResource(text), modifier, color = colors.onSurfaceVariant, style = fonts.bodyMedium)
}

@Composable
private fun ConnectionCard(connection: ConnectionState, catalog: Catalog?) {
    Column(Modifier.fillMaxWidth().background(colors.surface, card).padding(20.dp)) {
        val hint = when {
            !connection.connected -> R.string.connect_help
            connection.needsRebind -> R.string.reconnect
            !connection.remote || connection.apiVersion < 102 -> R.string.unsupported_api
            !connection.writable -> R.string.config_invalid
            !connection.system -> R.string.system_unavailable
            else -> null
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            val dot = if (hint == null) Color(0xFF27AF77) else Color(0xFFFF9E20)
            Box(Modifier.size(10.dp).background(dot, CircleShape))
            Spacer(Modifier.width(10.dp))
            Text(stringResource(if (connection.connected) R.string.online else R.string.offline),
                fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
        }
        if (hint != null) Caption(hint, Modifier.padding(top = 8.dp))
        HorizontalDivider(Modifier.padding(vertical = 14.dp), color = colors.onSurface.copy(alpha = 0.08f))
        fun scope(granted: Boolean) = when {
            !connection.connected -> R.string.unknown
            granted -> R.string.granted
            else -> R.string.denied
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Fact(R.string.system_scope, stringResource(scope(connection.systemScope)))
            Fact(R.string.audio_scope, stringResource(scope(connection.audioScope)))
            Fact(R.string.hook, stringResource(R.string.unknown))
            val check = catalog?.structure
            val reason = when {
                check == null -> stringResource(R.string.loading)
                "AIRecordService" in check.reason -> stringResource(R.string.service_failed)
                "AI Provider" in check.reason -> stringResource(R.string.provider_failed)
                check.isReady && catalog.ai != null -> check.reason + "，" + catalog.ai.reason
                else -> check.reason
            }
            Fact(R.string.compatibility, reason)
        }
    }
}

@Composable
private fun Fact(@StringRes label: Int, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(label), Modifier.weight(1f))
        Text(value, Modifier.weight(1.3f), color = colors.onSurfaceVariant, textAlign = TextAlign.End)
    }
}

@Composable
private fun Browser(state: AppsState, onAction: (AppsAction) -> Unit) {
    val catalog = state.catalog
    val rows = remember(catalog, state.refreshing, state.query, state.connection.snapshot) { state.available() }
    val focus = LocalFocusManager.current
    val back = stringResource(R.string.back)
    val tint = colors.onSurface
    Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onAction(AppsAction.Cancel) }, Modifier.semantics { contentDescription = back }) {
            Canvas(Modifier.size(24.dp)) {
                val left = Offset(4.dp.toPx(), center.y)
                drawLine(tint, left, Offset(20.dp.toPx(), center.y), 2.dp.toPx(), StrokeCap.Round)
                drawLine(tint, left, Offset(center.x, 4.dp.toPx()), 2.dp.toPx(), StrokeCap.Round)
                drawLine(tint, left, Offset(center.x, 20.dp.toPx()), 2.dp.toPx(), StrokeCap.Round)
            }
        }
        Text(stringResource(R.string.add), style = fonts.headlineSmall, fontWeight = FontWeight.Medium)
    }
    TextField(
        value = state.query,
        onValueChange = { onAction(AppsAction.Search(it)) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        shape = CircleShape,
        placeholder = { Text(stringResource(R.string.search)) },
        leadingIcon = {
            Canvas(Modifier.size(24.dp)) {
                drawCircle(tint, 7.dp.toPx(), Offset(10.dp.toPx(), 10.dp.toPx()), style = Stroke(2.dp.toPx()))
                drawLine(tint, Offset(15.dp.toPx(), 15.dp.toPx()), Offset(21.dp.toPx(), 21.dp.toPx()),
                    2.dp.toPx(), StrokeCap.Round)
            }
        },
        trailingIcon = if (state.query.isEmpty()) null else {
            {
                val clear = stringResource(R.string.clear)
                IconButton(onClick = { onAction(AppsAction.Search("")) }, Modifier.semantics { contentDescription = clear }) {
                    Text("×", fontSize = 24.sp)
                }
            }
        },
        colors = TextFieldDefaults.colors(
            focusedContainerColor = colors.surface, unfocusedContainerColor = colors.surface,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
        ),
    )
    val list = rememberLazyListState()
    LaunchedEffect(state.query) { list.scrollToItem(0) }
    LazyColumn(state = list, contentPadding = PaddingValues(vertical = 14.dp)) {
        item {
            val message = when {
                catalog == null || state.refreshing -> R.string.loading
                !catalog.visible -> R.string.no_visibility
                state.full -> R.string.limit
                !state.writable -> R.string.read_only
                !catalog.nativeVisible -> R.string.native_unknown
                else -> null
            }
            if (message != null) Caption(message, Modifier.padding(8.dp, 8.dp))
            if (!state.refreshing && catalog?.visible == true && rows.isEmpty()) {
                val empty = if (state.query.isBlank()) R.string.none_available else R.string.no_results
                Text(stringResource(empty), Modifier.fillMaxWidth().padding(vertical = 36.dp), textAlign = TextAlign.Center)
            }
        }
        items(rows, key = { it.packageName }) { row ->
            val enabled = state.writable && !state.refreshing && !state.full && row.identity != null
            AppItem(
                row,
                if (row.identity == null) R.string.identity_unknown else null,
                Modifier.clickable(enabled = enabled) {
                    focus.clearFocus()
                    onAction(AppsAction.Add(row))
                },
            )
        }
    }
}

@Composable
private fun AppItem(row: AppRow, @StringRes status: Int?, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) {
    Surface(Modifier.fillMaxWidth().padding(bottom = 8.dp), shape = card, color = colors.surface) {
        Row(modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            val packages = LocalContext.current.packageManager
            val px = with(LocalDensity.current) { 44.dp.roundToPx() }
            val icon by produceState<Bitmap?>(null, row, px) {
                if (row.installed) value = withContext(Dispatchers.IO) {
                    runCatching { packages.getApplicationIcon(row.packageName).toBitmap(px, px) }.getOrNull()
                }
            }
            Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                val image = icon
                if (image != null) Image(image.asImageBitmap(), null)
                else Text(row.label.take(1), style = fonts.headlineSmall, color = colors.primary)
            }
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Text(row.label, style = if (row.label == row.packageName) fonts.bodyMedium else fonts.titleMedium)
                if (row.label != row.packageName) Text(row.packageName, style = fonts.bodySmall, color = colors.onSurfaceVariant)
                if (status != null) Caption(status, Modifier.padding(top = 4.dp))
            }
            action()
        }
    }
}

@Composable
private fun Confirmation(edit: Edit, onAction: (AppsAction) -> Unit) {
    val add = edit.remove == null
    val cancel = { onAction(AppsAction.Cancel) }
    AlertDialog(
        onDismissRequest = cancel,
        containerColor = colors.surface,
        title = { Text(stringResource(if (add) R.string.add else R.string.remove)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(edit.row.label, style = fonts.titleMedium)
                if (edit.row.label != edit.row.packageName) Text(edit.row.packageName)
                Text(stringResource(if (add) R.string.warning else R.string.remove_warning))
                Text(stringResource(if (add) R.string.add_hint else R.string.disable_now))
            }
        },
        confirmButton = {
            TextButton(onClick = { onAction(AppsAction.Confirm) }) {
                Text(stringResource(if (add) R.string.confirm_add else R.string.confirm_remove),
                    color = if (add) colors.primary else colors.error)
            }
        },
        dismissButton = { TextButton(onClick = cancel) { Text(stringResource(R.string.cancel)) } },
    )
}
