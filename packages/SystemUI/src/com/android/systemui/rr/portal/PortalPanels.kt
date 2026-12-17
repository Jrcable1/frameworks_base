// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.rr.portal

import android.os.CancellationSignal
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.android.systemui.qs.panels.ui.compose.infinitegrid.TileColors
import com.android.systemui.qs.panels.ui.compose.infinitegrid.TileLook
import com.android.systemui.res.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun rememberRows(identity: Any, load: (CancellationSignal) -> List<PortalResult>): List<PortalResult>? =
    key(identity) {
        val signal = remember { CancellationSignal() }
        DisposableEffect(signal) { onDispose { signal.cancel() } }
        val rows by produceState<List<PortalResult>?>(null) {
            value = withContext(Dispatchers.IO) {
                try { load(signal) } catch (_: RuntimeException) { emptyList() }
            }
        }
        rows
    }

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PortalRow(row: PortalResult, colors: TileColors, choose: (PortalResult) -> Unit,
    more: ((PortalResult) -> Unit)? = null, look: TileLook? = null) {
    Row(Modifier.fillMaxWidth().combinedClickable(
        onLongClick = more?.let { action -> { action(row) } }, onClick = { choose(row) })
        .heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PortalResultIcon(row, colors.label)
        Column(Modifier.weight(1f)) {
            Text(row.title, color = colors.label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = look?.labelStyle ?: MaterialTheme.typography.titleSmall)
            Text(row.detail, color = colors.secondaryLabel, maxLines = 1,
                overflow = TextOverflow.Ellipsis, style = look?.secondaryLabelStyle ?: MaterialTheme.typography.bodySmall)
        }
        if (more != null) IconButton(onClick = { more(row) }) {
            Icon(Icons.Filled.MoreVert, stringResource(R.string.portal_more, row.title), tint = colors.label)
        }
    }
}

@Composable
private fun ActionLine(text: String, color: Color, action: () -> Unit) {
    Text(text, color = color, modifier = Modifier.fillMaxWidth().clickable(onClick = action)
        .padding(vertical = 14.dp, horizontal = 20.dp), style = MaterialTheme.typography.bodyLarge)
}

@Composable
internal fun ActionPanel(host: PortalActivity, row: PortalResult, choose: (PortalResult) -> Unit,
    more: (PortalResult) -> Unit, back: () -> Unit) {
    val opt = host.options
    val actions = rememberRows(row) { host.actionsMenu.menu(row, it) }
    var editing by remember(row) { mutableStateOf(false) }
    var name by remember(row) { mutableStateOf(opt.aliases[row.id].orEmpty()) }
    PortalSurface { look, colors ->
        val ink = colors.label
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
            item {
                ActionLine(stringResource(R.string.portal_back) + " · " + row.title, ink, back)
            }
            if (editing) {
                item {
                    val focus = remember { FocusRequester() }
                    val duplicate = opt.aliases.any { it.key != row.id && it.value.equals(name.trim(), true) }
                    BasicTextField(name, { if (it.length <= 40) name = it }, singleLine = true,
                        textStyle = MaterialTheme.typography.titleMedium.copy(color = ink),
                        cursorBrush = SolidColor(ink),
                        modifier = Modifier.fillMaxWidth().padding(18.dp).focusRequester(focus))
                    LaunchedEffect(Unit) { focus.requestFocus() }
                    if (duplicate) Text(stringResource(R.string.portal_duplicate), color = ink,
                        modifier = Modifier.padding(horizontal = 18.dp))
                    else if (name.isNotBlank()) ActionLine(stringResource(R.string.portal_save), ink) {
                        opt.alias(row.id, name)
                        back()
                    }
                    ActionLine(stringResource(R.string.portal_cancel), ink) { editing = false }
                }
            } else {
                if (actions == null) item { Text(stringResource(R.string.portal_loading), color = ink,
                    modifier = Modifier.padding(18.dp)) }
                else items(actions) { action ->
                    PortalRow(action, colors, choose, if (host.actionsMenu.supports(action)) more else null, look)
                }
                if (opt.pinning) item {
                    val pinned = row.id in opt.pins
                    val full = !pinned && opt.pins.size >= 5
                    if (full) Text(stringResource(R.string.portal_full), color = colors.secondaryLabel,
                        modifier = Modifier.padding(18.dp))
                    else ActionLine(stringResource(if (pinned) R.string.portal_unpin else R.string.portal_pin), ink) {
                        opt.pin(row.id)
                        back()
                    }
                }
                if (opt.naming) item {
                    ActionLine(stringResource(R.string.portal_alias), ink) { editing = true }
                }
                if (opt.appActions && row.id.startsWith("app:")) item {
                    ActionLine(stringResource(R.string.portal_hide), ink) {
                        opt.hide(row.id.substringAfter(':').substringBefore('/'))
                        back()
                    }
                }
                if (actions?.isEmpty() == true && !opt.naming && !opt.pinning && !row.id.startsWith("app:"))
                    item { Text(stringResource(R.string.portal_none), color = ink, modifier = Modifier.padding(18.dp)) }
            }
        }
    }
}

@Composable
internal fun ManagePanel(host: PortalActivity, back: () -> Unit) {
    val opt = host.options
    val pins = rememberRows(opt.pins) { signal -> opt.pins.mapNotNull { host.actionsMenu.resolve(it, signal) } }
    PortalSurface { look, colors ->
        val ink = colors.label
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
            item { ActionLine(stringResource(R.string.portal_done), ink, back) }
            if (opt.multi) {
                item { Text(stringResource(R.string.portal_providers), color = colors.secondaryLabel,
                    modifier = Modifier.padding(horizontal = 18.dp)) }
                items(opt.providers + PortalProvider.entries.filterNot { it in opt.providers },
                    key = { it.name }) { provider ->
                    val enabled = provider in opt.providers
                    Row(Modifier.fillMaxWidth().clickable { opt.provider(provider) }.padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(provider.label, color = ink, modifier = Modifier.weight(1f))
                        if (enabled) IconButton(onClick = { opt.provider(provider, true) }) {
                            Icon(Icons.Filled.ArrowUpward, stringResource(R.string.portal_first, provider.label), tint = ink)
                        }
                        Checkbox(enabled, onCheckedChange = { opt.provider(provider) },
                            colors = CheckboxDefaults.colors(checkedColor = ink,
                                uncheckedColor = ink, checkmarkColor = colors.background.copy(alpha = 1f)))
                    }
                }
            }
            if (opt.learning) item {
                ActionLine(stringResource(R.string.portal_reset), ink) { opt.reset() }
            }
            if (opt.pinning && opt.pins.isNotEmpty()) {
                item { Text(stringResource(R.string.portal_favorites), color = colors.secondaryLabel,
                    modifier = Modifier.padding(18.dp)) }
                itemsIndexed(opt.pins) { index, id ->
                    val title = pins?.find { it.id == id }?.title ?: "#${index + 1}"
                    ActionLine(stringResource(R.string.portal_remove, title), ink) { opt.pin(id) }
                }
            }
            if (opt.naming && opt.aliases.isNotEmpty()) {
                item { Text(stringResource(R.string.portal_names), color = colors.secondaryLabel,
                    modifier = Modifier.padding(18.dp)) }
                items(opt.aliases.keys.toList()) { id ->
                    ActionLine(stringResource(R.string.portal_remove, opt.aliases[id].orEmpty()), ink) {
                        opt.alias(id, "")
                    }
                }
            }
            if (opt.hidden.isNotEmpty()) {
                items(opt.hidden.toList()) { pkg ->
                    ActionLine(stringResource(R.string.portal_restore, pkg), ink) { opt.hide(pkg) }
                }
            }
        }
    }
}

@Composable
internal fun ProviderStrip(host: PortalActivity, term: String, choose: (PortalResult) -> Unit) {
    val providers = host.options.providers
    if (providers.isEmpty()) return
    PortalSurface { look, colors ->
        LazyRow(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 8.dp)) {
            items(providers, key = { it.name }) { provider ->
                val result = remember(provider, term, host) {
                    PortalResult(provider.label, "", symbol = Icons.Filled.Language,
                        loadIcon = provider.pkg?.let { pkg -> { _: Int -> host.packageManager.getApplicationIcon(pkg) } }
                    ) { provider.open(host, term) }
                }
                Row(Modifier.clickable { choose(result) }.heightIn(min = 48.dp).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    PortalResultIcon(result, colors.label)
                    Text(provider.label, color = colors.label, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PersonalRows(host: PortalActivity, choose: (PortalResult) -> Unit, more: (PortalResult) -> Unit) {
    val opt = host.options
    val suggest = opt.suggestions && opt.learning
    if (opt.pins.isEmpty() && (!suggest || opt.counts.isEmpty())) return
    val ids = opt.pins + if (suggest) opt.counts.entries.sortedByDescending { it.value }
        .map { it.key }.filterNot { it in opt.pins }.take(host.history.limit) else emptyList()
    val resolved = rememberRows(ids to opt.revision) { signal ->
        ids.mapNotNull { host.actionsMenu.resolve(it, signal) }
    } ?: return
    val pins = resolved.filter { it.id in opt.pins }
    if (pins.isNotEmpty()) PortalSurface { look, colors ->
        LazyRow(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 6.dp)) {
            items(pins) { row ->
                Column(Modifier.width(68.dp).combinedClickable(onLongClick = { more(row) },
                    onClick = { choose(row) }).padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    PortalResultIcon(row, colors.label)
                    Text(row.title, color = colors.label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
    val suggested = resolved.filterNot { it.id in opt.pins }
    if (suggested.isNotEmpty()) PortalSurface { look, colors ->
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
            item { Text(stringResource(R.string.portal_suggest), color = colors.secondaryLabel,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) }
            items(suggested) { row ->
                PortalRow(row, colors, choose, if (host.actionsMenu.supports(row)) more else null, look)
            }
        }
    }
}
