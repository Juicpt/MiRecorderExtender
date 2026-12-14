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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import im.ixz.mirecorderextender.R
import im.ixz.mirecorderextender.compat.recorder.RecorderProbe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
internal val card = RoundedCornerShape(22.dp)
private val groupTop = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)

@Composable
fun AppsScreen(state: AppsState, onAction: (AppsAction) -> Unit, openSettings: () -> Boolean) {
    LaunchedEffect(state.notice) {
        if (state.notice == Notice.ADDED || state.notice == Notice.REMOVED) {
            delay(4000L)
            onAction(AppsAction.DismissNotice)
        }
    }
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Night else Day) {
        BackHandler(state.browsing) { onAction(AppsAction.Cancel) }
        Surface(color = colors.background, contentColor = colors.onSurface) {
            Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 620.dp).fillMaxSize().padding(horizontal = 18.dp)) {
                    if (state.browsing) Browser(state, onAction) else Home(state, onAction, openSettings)
                }
            }
        }
        state.edit?.let { Confirmation(it, onAction) }
    }
}

@Composable
private fun Home(state: AppsState, onAction: (AppsAction) -> Unit, openSettings: () -> Boolean) {
    val catalog = state.catalog
    val primaryUser = catalog?.primaryUser != false && RecorderProbe.isPrimaryUser()
    val apps = remember(catalog, state.connection.snapshot) { catalog?.selected(state.connection.snapshot).orEmpty() }
    val list = rememberLazyListState()
    var manual by remember { mutableStateOf(false) }
    LaunchedEffect(state.notice, state.saving) {
        if (state.notice != null || state.saving) list.scrollToItem(0)
    }
    LazyColumn(state = list, contentPadding = PaddingValues(top = 20.dp, bottom = 24.dp)) {
        item {
            BasicText(
                stringResource(R.string.app_name), Modifier.padding(start = 4.dp, bottom = 20.dp),
                style = fonts.headlineSmall.copy(color = colors.onSurface,
                    fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
                autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = 26.sp), maxLines = 1,
            )
            HealthCard(state.health, recheckEnabled = !state.saving) { onAction(AppsAction.Recheck) }
            if (!primaryUser) return@item
            val message = when (state.notice) {
                Notice.ADDED -> R.string.saved_add
                Notice.REMOVED -> R.string.saved_remove
                Notice.FAILED -> R.string.save_failed
                Notice.CHANGED -> R.string.changed
                null -> if (state.saving) R.string.saving else null
            }
            if (message != null) {
                val error = state.notice == Notice.FAILED || state.notice == Notice.CHANGED
                Text(stringResource(message), Modifier.padding(start = 6.dp, top = 12.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                    style = fonts.bodyMedium, color = if (error) colors.error else colors.primary)
            }
            Row(
                Modifier.fillMaxWidth().padding(start = 6.dp, top = 12.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Caption(R.string.selected_apps, Modifier.weight(1f))
                Button(onClick = { onAction(AppsAction.Browse) }, enabled = !state.saving,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)) {
                    val plus = LocalContentColor.current
                    Canvas(Modifier.size(14.dp)) {
                        drawLine(plus, Offset(0f, center.y), Offset(size.width, center.y), 2.dp.toPx(), StrokeCap.Round)
                        drawLine(plus, Offset(center.x, 0f), Offset(center.x, size.height), 2.dp.toPx(), StrokeCap.Round)
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.add))
                }
            }
        }
        if (!primaryUser) return@LazyColumn
        if (apps.isEmpty()) item {
            val message = when {
                catalog == null -> R.string.loading
                state.connection.writable && !state.connection.needsRebind -> R.string.empty
                else -> R.string.unavailable
            }
            Caption(message, Modifier.fillMaxWidth().background(colors.surface, groupTop).padding(20.dp),
                TextAlign.Center)
        }
        itemsIndexed(apps, key = { _, app -> app.candidate.token }) { index, selected ->
            val row = selected.row
            val status = when (selected.status) {
                AppStatus.MISSING -> R.string.missing
                AppStatus.DISABLED -> R.string.disabled
                AppStatus.SYSTEM -> R.string.system_app
                AppStatus.NATIVE -> R.string.native_app
                AppStatus.UNVERIFIED -> R.string.identity_unknown
                AppStatus.REINSTALLED -> R.string.reinstalled
                AppStatus.PENDING -> null
            }
            var showPackage by rememberSaveable { mutableStateOf(false) }
            val shape = if (index == 0) groupTop else RectangleShape
            Column(Modifier.fillMaxWidth().background(colors.surface, shape)) {
                if (index > 0) InsetDivider()
                Row(Modifier.padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    val action = stringResource(if (showPackage) R.string.hide_package else R.string.show_package)
                    val label = if (row.label == row.packageName) Modifier else {
                        Modifier.clickable(onClickLabel = action, role = Role.Button) { showPackage = !showPackage }
                    }
                    AppItem(row, status, Modifier.weight(1f).then(label), showPackage)
                    TextButton(
                        onClick = { onAction(AppsAction.Remove(selected)) }, enabled = state.writable,
                        colors = ButtonDefaults.textButtonColors(contentColor = colors.error),
                    ) { Text(stringResource(R.string.remove)) }
                }
            }
        }
        item {
            Column(Modifier.background(colors.surface, RoundedCornerShape(bottomStart = 22.dp, bottomEnd = 22.dp))) {
                InsetDivider()
                if (manual) {
                    Caption(R.string.manual_settings, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite })
                }
                Row(
                    Modifier.fillMaxWidth().clickable(role = Role.Button) {
                        manual = !runCatching(openSettings).getOrDefault(false)
                    }.heightIn(min = 54.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.open_settings), Modifier.weight(1f),
                        color = colors.primary, style = fonts.bodyLarge)
                    Chevron()
                }
            }
        }
    }
}

@Composable
private fun Caption(@StringRes text: Int, modifier: Modifier = Modifier, align: TextAlign = TextAlign.Start) {
    Text(stringResource(text), modifier, color = colors.onSurfaceVariant, style = fonts.bodyMedium, textAlign = align)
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
                    Canvas(Modifier.size(14.dp)) {
                        drawLine(tint, Offset.Zero, Offset(size.width, size.height), 2.dp.toPx(), StrokeCap.Round)
                        drawLine(tint, Offset(0f, size.height), Offset(size.width, 0f), 2.dp.toPx(), StrokeCap.Round)
                    }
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
            Surface(Modifier.fillMaxWidth().padding(bottom = 8.dp), shape = card, color = colors.surface) {
                AppItem(
                    row, if (row.identity == null) R.string.identity_unknown else null,
                    Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button) {
                        focus.clearFocus()
                        onAction(AppsAction.Add(row))
                    }.padding(horizontal = 16.dp),
                    showPackage = true,
                )
            }
        }
    }
}

@Composable
private fun AppItem(row: AppRow, @StringRes status: Int?, modifier: Modifier, showPackage: Boolean) {
    Row(modifier.heightIn(min = 72.dp).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        val packages = LocalContext.current.packageManager
        val px = with(LocalDensity.current) { 40.dp.roundToPx() }
        val icon = rememberAppIcon(row, px) { name, size -> packages.getApplicationIcon(name).toBitmap(size, size) }
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            if (icon != null) Image(icon.asImageBitmap(), null, Modifier.fillMaxSize())
            else Box(Modifier.fillMaxSize().background(colors.primary.copy(alpha = .1f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center) {
                Text(row.label.take(1), style = fonts.titleLarge, color = colors.primary)
            }
        }
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Text(row.label, style = if (row.label == row.packageName) fonts.bodyMedium else fonts.titleMedium)
            if (showPackage && row.label != row.packageName) {
                Text(row.packageName, style = fonts.bodySmall, color = colors.onSurfaceVariant)
            }
            if (status != null) Caption(status, Modifier.padding(top = 4.dp))
        }
    }
}

// produceState 仅重启任务时会保留上次值，整组重建才能立即清除旧图标。
@Composable
internal fun rememberAppIcon(row: AppRow, px: Int, load: (String, Int) -> Bitmap): Bitmap? {
    if (!row.installed) return null
    return key(row, px) {
        produceState<Bitmap?>(null) {
            value = withContext(Dispatchers.IO) { runCatching { load(row.packageName, px) }.getOrNull() }
        }.value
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
                Text(stringResource(if (add) R.string.add_hint else R.string.remove_warning))
                Text(stringResource(if (add) R.string.warning else R.string.disable_now))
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
