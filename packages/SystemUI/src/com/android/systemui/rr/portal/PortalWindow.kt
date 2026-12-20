// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.rr.portal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.service.quicksettings.Tile.STATE_ACTIVE
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.android.systemui.qs.panels.shared.model.*
import com.android.systemui.qs.panels.ui.compose.infinitegrid.*
import com.android.systemui.res.R
import com.android.systemui.rr.RrTextColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Keep custom QS text when readable, including on translucent or accented fills. */
private fun Color.readableOn(surface: Color): Color {
    val bg = surface.luminance()
    val fg = compositeOver(surface).luminance()
    if ((maxOf(bg, fg) + .05f) >= 4.5f * (minOf(bg, fg) + .05f)) return this
    return if (bg > .179f) Color.Black else Color.White
}

/** Field, history and matches share the selected QS active material. */
@Composable
internal fun PortalSurface(content: @Composable (TileLook, TileColors) -> Unit) {
    val look = tileLook(tileShapeStyle())
    val paint = tilePaintStyle()
    val tweaks = LocalQsTweaks.current
    val glass = LocalQsGlass.current
    val tune = LocalQsGlassTune.current
    val tone = tweaks.accent?.let { Color(it) }
    val scheme = MaterialTheme.colorScheme
    val stock = TileColors(scheme.primary, scheme.primary, scheme.onPrimary,
        scheme.onPrimary, scheme.onPrimary)
    val base = (styledTileColors(paint, STATE_ACTIVE, false, tone) ?: stock)
        .withFills(tweaks, STATE_ACTIVE, tone, false, false)
        .withBacking(tweaks.iconBacking, true, tone)
    val colors = if (paint == QsStyle.ORIGIN) base else base.glassy(glass, true, tune)
    val radius = look.activeRadius
    val shape = RoundedCornerShape(radius)
    val custom = tweaks.onFill != null
    val glow = tweaks.glow
    val outer = when {
        glow != null -> Modifier.tweakGlow(true, radius, glow, tone)
        custom -> Modifier
        paint == QsStyle.NEON -> Modifier.neonGlow(true, radius, tone)
        paint == QsStyle.GLASS -> Modifier.glassGlow(true, radius, tone)
        else -> Modifier
    }
    val trim = when {
        tweaks.onFill == QsOnFill.OUTLINE ->
            Modifier.styleOutline(true, shape, Color.Transparent, 1.5.dp, tone)
        tweaks.onFill == QsOnFill.GRADIENT ->
            Modifier.remixFill(true, glassAlphas(glass, tune)?.first ?: 1f, tone)
        custom -> Modifier
        paint == QsStyle.REMIX ->
            Modifier.remixFill(true, glassAlphas(glass, tune)?.first ?: 1f, tone)
        paint == QsStyle.GLASS && glass != QsGlass.LIQUID -> Modifier.glassBorder(true, shape, tone)
        paint == QsStyle.NEON || paint == QsStyle.BLUEPRINT ->
            Modifier.styleOutline(true, shape, scheme.outline,
                if (paint == QsStyle.NEON) 1.5.dp else 1.dp, tone)
        paint == QsStyle.SOFT && tweaks.depth != QsTileDepth.FLAT -> Modifier.softInset(true, shape)
        else -> Modifier
    }
    val backing = scheme.surface.copy(alpha = if (glass == QsGlass.SOLID) 1f else .72f)
    val surface = colors.background.compositeOver(backing.compositeOver(Color.DarkGray))
    val primary = RrTextColors.qsLabel(colors.label).readableOn(surface)
    val secondary = RrTextColors.qsLabel(colors.secondaryLabel, secondary = true).readableOn(surface)
    val rim = if (glass == QsGlass.LIQUID) {
        Modifier.border(1.dp, Color.White.copy(alpha = .22f), shape)
            .then(if (tune.sheen) Modifier.liquidSheen(shape) else Modifier)
    } else Modifier
    Box(Modifier.fillMaxWidth().then(outer).clip(shape)
        .background(backing)
        .background(colors.background).then(trim).then(rim)) {
        content(look, colors.copy(label = primary, secondaryLabel = secondary))
    }
}

/** LazyColumn owns each icon request. A new result never inherits the previous row's icon. */
@Composable
internal fun PortalResultIcon(result: PortalResult, tint: Color) {
    val load = result.loadIcon
    val dpi = LocalConfiguration.current.densityDpi
    val size = with(LocalDensity.current) { 32.dp.roundToPx() }
    val image = if (load == null) null else key(load, dpi, size) {
        val bitmap by produceState<ImageBitmap?>(null) {
            value = withContext(Dispatchers.IO) {
                try {
                    val icon = load(dpi)?.mutate() ?: return@withContext null
                    val pixels = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                    icon.setBounds(0, 0, size, size)
                    icon.draw(Canvas(pixels))
                    pixels.asImageBitmap()
                } catch (e: RuntimeException) {
                    null
                } catch (e: android.content.pm.PackageManager.NameNotFoundException) {
                    null
                }
            }
        }
        bitmap
    }
    Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
        when {
            image != null -> Image(image, null, Modifier.size(32.dp))
            result.symbol != null -> Icon(result.symbol, null, Modifier.size(24.dp), tint)
            else -> Icon(painterResource(R.drawable.portal_mark), null, Modifier.size(24.dp), tint)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PortalWindow(
    host: PortalActivity,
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
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val imeVisible = WindowInsets.isImeVisible
    var fieldFocused by remember { mutableStateOf(false) }
    var selected by remember(query) { mutableStateOf<PortalResult?>(null) }
    var managing by remember {
        mutableStateOf(host.intent.action == "com.android.systemui.rr.portal.MANAGE")
    }
    LaunchedEffect(query) { if (query.isNotEmpty()) managing = false }
    val more: (PortalResult) -> Unit = { row ->
        keyboard?.hide()
        focusManager.clearFocus()
        managing = false
        selected = row
    }
    val back: () -> Unit = {
        selected = null
        managing = false
    }
    val revision = host.options.revision
    LaunchedEffect(revision) { if (revision != 0) host.refreshPortal() }
    BackHandler { if (selected != null || managing) back() else dismiss() }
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
    val topInset = WindowInsets.statusBarsIgnoringVisibility.union(WindowInsets.displayCutout)
    Box(Modifier.fillMaxSize()) {
        // Paint behind the real icons only. Leave taps and gestures to the status bar and Island.
        Spacer(Modifier.fillMaxWidth().windowInsetsTopHeight(topInset)
            .background(Color.Black.copy(alpha = .32f)))
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .34f))
            .clickable(remember { MutableInteractionSource() }, indication = null) {
                // Focus clears before the IME animation finishes, so a quick second tap can exit.
                if (query.isNotBlank() && imeVisible && fieldFocused) {
                    keyboard?.hide()
                    focusManager.clearFocus()
                } else {
                    dismiss()
                }
            })
        Column(
            Modifier.align(Alignment.TopCenter).windowInsetsPadding(
                WindowInsets.safeDrawing.union(topInset)
            )
                .widthIn(max = 620.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            PortalSurface { look, colors ->
                val ink = colors.label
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
                        modifier = Modifier.weight(1f).focusRequester(focus)
                            .onFocusChanged { fieldFocused = it.isFocused },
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
                    if (host.options.manageable) {
                        IconButton(onClick = {
                            keyboard?.hide()
                            focusManager.clearFocus()
                            selected = null
                            managing = !managing
                        }) {
                            Icon(Icons.Filled.Tune, stringResource(R.string.portal_manage), tint = ink)
                        }
                    }
                    IconButton(onClick = { if (query.isEmpty()) dismiss() else edit("") }) {
                        Icon(painterResource(R.drawable.ic_close),
                            stringResource(if (query.isEmpty()) R.string.portal_close else R.string.portal_clear),
                            tint = ink)
                    }
                }
            }
            val selection = selected
            if (managing) {
                ManagePanel(host, back)
                return@Column
            }
            if (selection != null) {
                key(selection) { ActionPanel(host, selection, choose, more, back) }
                return@Column
            }
            if (query.isEmpty()) PersonalRows(host, choose, more)
            if (query.isNotBlank() && host.options.multi) ProviderStrip(host, query.trim(), choose)
            // Visibility follows the raw field immediately, independently of the lookup delay.
            if (query.isEmpty() && recent.isNotEmpty()) {
                PortalSurface { look, colors ->
                    val primary = colors.label
                    val secondary = colors.secondaryLabel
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
                PortalSurface { look, colors ->
                    val primary = colors.label
                    val secondary = colors.secondaryLabel
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                        if (results.isEmpty()) {
                            item {
                                Text(stringResource(if (busy) R.string.portal_loading else R.string.portal_empty),
                                    modifier = Modifier.padding(18.dp), color = secondary)
                            }
                        }
                        items(results) { row ->
                            PortalRow(row, colors, choose, if (host.actionsMenu.supports(row)) more else null, look)
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(focus) {
        if (managing) keyboard?.hide() else focus.requestFocus()
    }
}
