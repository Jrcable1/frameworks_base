// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.rr.portal

import android.service.quicksettings.Tile.STATE_ACTIVE
import android.service.quicksettings.Tile.STATE_INACTIVE
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.android.systemui.qs.panels.shared.model.*
import com.android.systemui.qs.panels.ui.compose.infinitegrid.*
import com.android.systemui.res.R
import com.android.systemui.rr.RrTextColors

/** Use the QS material and dimensions without creating a panel, a tile or a motion engine. */
@Composable
private fun PortalSurface(active: Boolean, content: @Composable (TileLook, TileColors) -> Unit) {
    val look = tileLook(tileShapeStyle())
    val paint = tilePaintStyle()
    val tweaks = LocalQsTweaks.current
    val glass = LocalQsGlass.current
    val tune = LocalQsGlassTune.current
    val tone = tweaks.accent?.let { Color(it) }
    val state = if (active) STATE_ACTIVE else STATE_INACTIVE
    val scheme = MaterialTheme.colorScheme
    val stock = if (active) {
        TileColors(scheme.primary, scheme.primary, scheme.onPrimary, scheme.onPrimary, scheme.onPrimary)
    } else {
        TileColors(scheme.surfaceContainerHigh, scheme.surfaceContainerHigh, scheme.onSurface,
            scheme.onSurfaceVariant, scheme.onSurface)
    }
    val base = (styledTileColors(paint, state, false, tone) ?: stock)
        .withFills(tweaks, state, tone, false, false)
        .withBacking(tweaks.iconBacking, active, tone)
    val colors = if (active && paint == QsStyle.ORIGIN) base else base.glassy(glass, active, tune)
    val radius = if (active) look.activeRadius else look.inactiveRadius
    val shape = RoundedCornerShape(radius)
    val custom = if (active) tweaks.onFill != null else tweaks.offFill != null
    val outline = if (active) tweaks.onFill == QsOnFill.OUTLINE else tweaks.offFill == QsOffFill.OUTLINE
    val glow = tweaks.glow
    val outer = when {
        glow != null -> Modifier.tweakGlow(active, radius, glow, tone)
        custom -> Modifier
        paint == QsStyle.NEON -> Modifier.neonGlow(active, radius, tone)
        paint == QsStyle.GLASS -> Modifier.glassGlow(active, radius, tone)
        else -> Modifier
    }
    val trim = when {
        outline -> Modifier.styleOutline(active, shape, scheme.outline, 1.dp, tone)
        active && tweaks.onFill == QsOnFill.GRADIENT ->
            Modifier.remixFill(true, glassAlphas(glass, tune)?.first ?: 1f, tone)
        custom -> Modifier
        paint == QsStyle.REMIX ->
            Modifier.remixFill(active, glassAlphas(glass, tune)?.first ?: 1f, tone)
        paint == QsStyle.GLASS -> Modifier.glassBorder(active, shape, tone)
        paint == QsStyle.NEON || paint == QsStyle.BLUEPRINT ->
            Modifier.styleOutline(active, shape, scheme.outline, 1.dp, tone)
        paint == QsStyle.SOFT && tweaks.depth != QsTileDepth.FLAT -> Modifier.softInset(active, shape)
        else -> Modifier
    }
    // Transparent tile looks normally sit on the shade. Supply a local backing over arbitrary apps.
    val backing = if (glass == QsGlass.SOLID) 1f else if (active) .72f else .84f
    val rim = if (glass == QsGlass.LIQUID) {
        Modifier.border(1.dp, Color.White.copy(alpha = .22f), shape)
            .then(if (tune.sheen) Modifier.liquidSheen(shape) else Modifier)
    } else Modifier
    Box(Modifier.fillMaxWidth().then(outer).clip(shape)
        .background(scheme.surface.copy(alpha = backing))
        .background(colors.background).then(trim).then(rim)) {
        content(look, colors)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PortalWindow(
    query: String,
    results: List<PortalResult>,
    busy: Boolean,
    recent: List<String>,
    removeRecent: (String?) -> Unit,
    edit: (String) -> Unit,
    choose: (PortalResult) -> Unit,
    dismiss: () -> Unit,
    preferences: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    BackHandler { dismiss() }
    val glass = LocalQsGlass.current
    val window = (androidx.compose.ui.platform.LocalContext.current as? PortalActivity)?.window
    val blur = with(LocalDensity.current) { 16.dp.roundToPx() }
    DisposableEffect(window, glass, blur) {
        if (window != null && glass != QsGlass.SOLID && window.windowManager.isCrossWindowBlurEnabled) {
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            window.attributes = window.attributes.apply { blurBehindRadius = blur }
        }
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND) }
    }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .34f))
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = dismiss))
        Column(
            Modifier.align(Alignment.TopCenter).windowInsetsPadding(
                WindowInsets.safeDrawing.union(WindowInsets.statusBarsIgnoringVisibility)
            )
                .widthIn(max = 620.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            PortalSurface(true) { look, colors ->
                val ink = RrTextColors.qsLabel(colors.label)
                val style = look.labelStyle ?: MaterialTheme.typography.titleMedium
                val badge = when (tileShapeStyle()) {
                    QsStyle.CIRCLES -> CircleShape
                    QsStyle.SHAPES -> RoundedCornerShape(6.dp, 18.dp, 6.dp, 18.dp)
                    QsStyle.DUO -> RoundedCornerShape(look.activeRadius, 0.dp, 0.dp, look.activeRadius)
                    else -> RoundedCornerShape(12.dp)
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = look.height.coerceIn(52.dp, 80.dp))
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = preferences) {
                        Icon(painterResource(R.drawable.portal_mark), stringResource(R.string.portal_bar),
                            Modifier.size(40.dp).background(colors.iconBackground, badge).padding(7.dp),
                            tint = colors.icon)
                    }
                    Box(Modifier.padding(end = 12.dp).width(1.dp).height(20.dp)
                        .background(ink.copy(alpha = .28f)))
                    BasicTextField(
                        value = query,
                        onValueChange = edit,
                        modifier = Modifier.weight(1f).focusRequester(focus),
                        singleLine = true,
                        textStyle = style.copy(color = ink),
                        cursorBrush = SolidColor(ink),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { defaultKeyboardAction(ImeAction.Done) }),
                        decorationBox = { field ->
                            Box(contentAlignment = Alignment.CenterStart) {
                                if (query.isEmpty()) {
                                    val title = stringResource(R.string.portal_name)
                                    Text(if (look.caps) title.uppercase() else title, color = ink, style = style)
                                }
                                field()
                            }
                        }
                    )
                    IconButton(onClick = { if (query.isEmpty()) dismiss() else edit("") }) {
                        Icon(painterResource(R.drawable.ic_close),
                            stringResource(if (query.isEmpty()) R.string.portal_close else R.string.portal_clear),
                            tint = ink)
                    }
                }
            }
            // Visibility follows the raw field immediately, independently of the lookup delay.
            if (query.isEmpty() && recent.isNotEmpty()) {
                PortalSurface(false) { look, colors ->
                    val primary = RrTextColors.qsLabel(colors.label)
                    val secondary = RrTextColors.qsLabel(colors.secondaryLabel, secondary = true)
                    LazyColumn(Modifier.fillMaxWidth()) {
                        item {
                            Row(Modifier.fillMaxWidth().padding(start = 16.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.portal_recent),
                                    modifier = Modifier.weight(1f), color = secondary,
                                    style = MaterialTheme.typography.labelLarge)
                                Text(stringResource(R.string.portal_clear_history),
                                    modifier = Modifier.clickable { removeRecent(null) }
                                        .padding(horizontal = 16.dp, vertical = 14.dp),
                                    color = primary, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                        items(recent, key = { it }) { term ->
                            Row(Modifier.fillMaxWidth().padding(start = 16.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text(term, modifier = Modifier.weight(1f)
                                    .clickable { edit(term) }.padding(vertical = 14.dp),
                                    color = primary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = look.labelStyle ?: MaterialTheme.typography.bodyLarge)
                                IconButton(onClick = { removeRecent(term) }) {
                                    Icon(painterResource(R.drawable.ic_close),
                                        stringResource(R.string.portal_remove_recent, term),
                                        tint = secondary)
                                }
                            }
                        }
                    }
                }
            } else if (query.isNotBlank()) {
                PortalSurface(false) { look, colors ->
                    val primary = RrTextColors.qsLabel(colors.label)
                    val secondary = RrTextColors.qsLabel(colors.secondaryLabel, secondary = true)
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                        if (results.isEmpty()) {
                            item {
                                Text(stringResource(if (busy) R.string.portal_loading else R.string.portal_empty),
                                    modifier = Modifier.padding(18.dp), color = secondary)
                            }
                        }
                        items(results) { result ->
                            Column(Modifier.fillMaxWidth().clickable { choose(result) }
                                .heightIn(min = 52.dp).padding(horizontal = 18.dp, vertical = 10.dp)) {
                                Text(result.title, color = primary, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = look.labelStyle ?: MaterialTheme.typography.titleSmall)
                                Text(result.detail, color = secondary, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = look.secondaryLabelStyle ?: MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(focus) { focus.requestFocus() }
}
