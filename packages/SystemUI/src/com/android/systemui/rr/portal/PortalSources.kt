// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.rr.portal

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Intent
import android.content.pm.LauncherApps
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Process
import android.provider.ContactsContract.Contacts
import android.provider.MediaStore
import android.provider.Settings
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Accessibility
import androidx.compose.material.icons.filled.AirplanemodeActive
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Brightness6
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.ui.graphics.vector.ImageVector
import com.android.systemui.res.R

internal data class PortalResult(
    val title: String,
    val detail: String,
    val remember: Boolean = false,
    val symbol: ImageVector? = null,
    val loadIcon: ((Int) -> Drawable?)? = null,
    val id: String = "",
    val contactId: Long = -1,
    val run: () -> Unit,
)

internal fun portalDestination(section: String, key: String = "") =
    Intent().setClassName("com.android.settings", "com.android.settings.PortalDestinationActivity")
        .putExtra("section", section)
        .also { if (key.isNotEmpty()) it.putExtra("preference", key) }

internal fun String.matchesPortal(term: String): Boolean =
    term.split(' ').all { contains(it, ignoreCase = true) }

/** Owned by one open Portal window. Only cache launchable labels for this session. */
internal class PortalSources(private val host: PortalActivity) {
    private val resolver = host.contentResolver
    @Volatile private var apps: List<PortalResult>? = null

    fun enabled(key: String, default: Boolean = false): Boolean =
        Settings.System.getInt(resolver, "rr_portal_" + key, if (default) 1 else 0) == 1

    // Resolve the same contact viewer that tapping the result would use. Never read photos.
    private fun contactIcon(intent: Intent): (Int) -> Drawable? = {
        Intent(intent).resolveActivity(host.packageManager)?.takeUnless { it.packageName == "android" }
            ?.let { host.packageManager.getApplicationIcon(it.packageName) }
    }

    private fun target(label: String, detail: Int, intent: Intent, symbol: ImageVector? = null) =
        PortalResult(label, host.getString(detail),
            remember = detail == R.string.portal_prefs || detail == R.string.portal_remixer,
            symbol = symbol,
            loadIcon = if (detail == R.string.portal_contact) contactIcon(intent) else null,
        ) { host.open(intent) }

    private val options get() = host.options

    private fun matches(label: String, words: String, term: String) =
        term.isEmpty() || "$label $words".matchesPortal(term) ||
            (options.initials && PortalMatching.initials(label, term))

    private fun ordered(rows: List<PortalResult>, term: String) =
        PortalMatching.sorted(rows, term, options.counts, options.aliases, options.initials)

    fun settings(term: String): List<PortalResult> {
        val rows = mutableListOf<PortalResult>()
        fun setting(id: Int, action: String, words: String, symbol: ImageVector) {
            val label = host.getString(id)
            if (matches(label, words, term)) {
                rows += target(label, R.string.portal_prefs, Intent(action).setPackage("com.android.settings"), symbol)
                    .copy(id = "setting:" + host.resources.getResourceEntryName(id))
            }
        }
        fun remix(id: Int, section: String, key: String, words: String) {
            val label = host.getString(id)
            if (matches(label, "$words $section remixer", term)) {
                rows += target(label, R.string.portal_remixer, portalDestination(section, key))
                    .copy(id = "setting:" + host.resources.getResourceEntryName(id))
            }
        }
        if ("remixer customization".matchesPortal(term)) {
            rows += target(host.getString(R.string.portal_remixer), R.string.portal_prefs,
                Intent("com.resurrection.settings.REMIXER").setPackage("com.android.settings")).copy(id = "setting:remixer")
        }
        setting(R.string.portal_wifi, Settings.ACTION_WIFI_SETTINGS, "internet wifi networks", Icons.Filled.Wifi)
        setting(R.string.portal_bt, Settings.ACTION_BLUETOOTH_SETTINGS, "devices headphones", Icons.Filled.Bluetooth)
        setting(R.string.portal_battery, Intent.ACTION_POWER_USAGE_SUMMARY, "power graph temperature", Icons.Filled.BatteryFull)
        setting(R.string.portal_display, Settings.ACTION_DISPLAY_SETTINGS, "brightness refresh rate rotation", Icons.Filled.Brightness6)
        setting(R.string.portal_sound, Settings.ACTION_SOUND_SETTINGS, "volume audio", Icons.AutoMirrored.Filled.VolumeUp)
        setting(R.string.portal_net, Settings.ACTION_WIRELESS_SETTINGS, "data hotspot mobile", Icons.Filled.CellTower)
        setting(R.string.portal_air, Settings.ACTION_AIRPLANE_MODE_SETTINGS, "flight", Icons.Filled.AirplanemodeActive)
        setting(R.string.portal_about, Settings.ACTION_DEVICE_INFO_SETTINGS, "device model build", Icons.Filled.Info)
        setting(R.string.portal_storage, Settings.ACTION_INTERNAL_STORAGE_SETTINGS, "disk space", Icons.Filled.Storage)
        setting(R.string.portal_notifs, Settings.ACTION_NOTIFICATION_SETTINGS, "alerts", Icons.Filled.Notifications)
        setting(R.string.portal_access, Settings.ACTION_ACCESSIBILITY_SETTINGS, "talkback", Icons.Filled.Accessibility)
        setting(R.string.portal_location, Settings.ACTION_LOCATION_SOURCE_SETTINGS, "gps", Icons.Filled.LocationOn)
        setting(R.string.portal_apps, Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS, "manage applications", Icons.Filled.Apps)
        setting(R.string.portal_privacy, Settings.ACTION_PRIVACY_SETTINGS, "permissions", Icons.Filled.PrivacyTip)
        setting(R.string.portal_date, Settings.ACTION_DATE_SETTINGS, "timezone", Icons.Filled.CalendarMonth)
        setting(R.string.portal_security, Settings.ACTION_SECURITY_SETTINGS, "fingerprint unlock", Icons.Filled.Security)
        remix(R.string.portal_portal, "portal", "", "gesture three fingers swipe up")
        remix(R.string.portal_notifcolors, "notification_colors", "", "primary secondary colour")
        remix(R.string.portal_island, "statusbar", "island_page", "notifications camera cutout")
        remix(R.string.portal_camera, "statusbar", "status_bar_clock_rr_style", "time clock position")
        remix(R.string.portal_battery_style, "statusbar", "status_bar_battery_style", "icon percentage")
        remix(R.string.portal_qs_style, "qs", "remixer_qs_style", "qs glass neon bento tiles")
        remix(R.string.portal_qs_text, "qs", "rr_qs_text_primary", "qs label primary secondary colour")
        remix(R.string.portal_qs_motion, "qs", "remixer_qs_motion", "quick settings animation")
        remix(R.string.portal_headers, "qs", "remixer_headers", "qs wallpaper")
        remix(R.string.portal_glass, "theme", "remixer_liquid_glass", "blur")
        remix(R.string.portal_fonts, "theme", "remixer_fonts", "typeface")
        remix(R.string.portal_accents, "theme", "remixer_accents", "theme colour")
        remix(R.string.portal_looks, "theme", "remixer_looks", "theme")
        remix(R.string.portal_styles, "theme", "remixer_settings_style", "appearance")
        remix(R.string.portal_boot, "theme", "remixer_boot_animation", "startup")
        remix(R.string.portal_off, "theme", "remixer_screen_off", "sleep")
        remix(R.string.portal_edge, "notifications", "edge_light", "notification")
        remix(R.string.portal_lock, "lockscreen", "remixer_clock_faces", "lockscreen")
        remix(R.string.portal_depth, "lockscreen", "remixer_depth", "lockscreen")
        remix(R.string.portal_night, "lockscreen", "remixer_nightstand", "charging")
        remix(R.string.portal_charging, "lockscreen", "remixer_charging_animation", "battery")
        remix(R.string.portal_nowbar, "lockscreen", "now_bar_page", "media")
        remix(R.string.portal_pie, "navigation", "pie_page", "gestures shortcuts")
        remix(R.string.portal_sidebar, "navigation", "sidebar_page", "apps")
        remix(R.string.portal_workbench, "navigation", "remixer_workbench", "multitasking")
        remix(R.string.portal_navbar, "navbar", "", "gesture pill buttons")
        remix(R.string.portal_pulse, "navigation", "remixer_pulse", "music visualizer")
        remix(R.string.portal_haptics, "misc", "remixer_haptics", "vibration")
        remix(R.string.portal_volume, "misc", "volume_page", "audio sound")
        remix(R.string.portal_backup, "misc", "backup_page", "restore")
        return if (term.isEmpty()) rows else ordered(rows, term).take(8)
    }

    private fun applications(term: String, signal: CancellationSignal): List<PortalResult> {
        val launcher = host.getSystemService(LauncherApps::class.java) ?: return emptyList()
        val installed = apps ?: launcher.getActivityList(null, Process.myUserHandle()).map { info ->
            signal.throwIfCanceled()
            app(launcher, info)
        }.also { if (!signal.isCanceled) apps = it }
        val parts = term.split(' ')
        val hidden = options.hidden
        val abbreviate = options.initials
        return ordered(installed.filter { result ->
            signal.throwIfCanceled()
            (hidden.isEmpty() || result.id.substringAfter(':').substringBefore('/') !in hidden) &&
                (parts.all { result.title.contains(it, ignoreCase = true) } ||
                    (abbreviate && PortalMatching.initials(result.title, term)))
        }, term).take(5)
    }

    fun app(launcher: LauncherApps, info: android.content.pm.LauncherActivityInfo): PortalResult {
        val component = info.componentName
        return PortalResult(info.label.toString(), host.getString(R.string.portal_app), remember = true,
            id = "app:" + component.flattenToString(),
            symbol = Icons.Filled.Apps, loadIcon = { dpi -> info.getBadgedIcon(dpi) }) {
            launcher.startMainActivity(component, Process.myUserHandle(), null, null)
        }
    }

    fun contactsAt(filter: Uri, signal: CancellationSignal): List<PortalResult> = buildList {
        val args = Bundle().apply { putInt(ContentResolver.QUERY_ARG_LIMIT, 4) }
        resolver.query(filter, arrayOf(Contacts._ID, Contacts.DISPLAY_NAME, Contacts.LOOKUP_KEY), args, signal)?.use {
            while (size < 4 && it.moveToNext()) {
                signal.throwIfCanceled()
                val name = it.getString(1) ?: continue
                val uri = ContentUris.withAppendedId(Contacts.CONTENT_URI, it.getLong(0))
                add(target(name, R.string.portal_contact, Intent(Intent.ACTION_VIEW, uri), Icons.Filled.Contacts)
                    .copy(id = "contact:" + it.getString(2), contactId = it.getLong(0)))
            }
        }
    }

    private fun files(term: String, signal: CancellationSignal): List<PortalResult> = buildList {
        if (term.all { it == '%' || it == '_' || it.isWhitespace() }) return@buildList
        val collection = MediaStore.Files.getContentUri("external")
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
                "_display_name LIKE ? AND mime_type IS NOT NULL" +
                    " AND is_pending = 0 AND is_trashed = 0")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("%$term%"))
            putInt(ContentResolver.QUERY_ARG_LIMIT, 5)
        }
        resolver.query(collection, arrayOf("_id", "_display_name", "mime_type"), args, signal)?.use {
            while (size < 5 && it.moveToNext()) {
                signal.throwIfCanceled()
                val name = it.getString(1) ?: continue
                if (!name.contains(term, ignoreCase = true)) continue
                val uri = ContentUris.withAppendedId(collection, it.getLong(0))
                val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, it.getString(2))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                add(target(name, R.string.portal_file, intent, Icons.Filled.Description))
            }
        }
    }

    private fun webResults(term: String): PortalResult {
        return PortalResult(term, host.getString(R.string.portal_web), symbol = Icons.Filled.Language) {
            // Resolve the user's browser at tap time. Avoid handing a search URL to an app link.
            val url = Uri.parse("https://www.google.com/search").buildUpon()
                .appendQueryParameter("q", term).build()
            val intent = Intent(Intent.ACTION_VIEW, url).addCategory(Intent.CATEGORY_BROWSABLE)
            val browser = host.packageManager.getDefaultBrowserPackageNameAsUser(host.userId)
            if (!browser.isNullOrBlank()) intent.setPackage(browser)
            host.open(intent)
        }
    }

    /** A missing provider or denied permission must not discard other categories. */
    fun find(term: String, signal: CancellationSignal): List<PortalResult> = buildList {
        fun source(key: String, default: Boolean, load: () -> List<PortalResult>) {
            signal.throwIfCanceled()
            try {
                if (enabled(key, default)) addAll(load())
            } catch (error: RuntimeException) {
                signal.throwIfCanceled()
                android.util.Log.w("Portal", "Unavailable category: $key")
            }
        }
        source("settings", true) { settings(term) }
        source("apps", true) { applications(term, signal) }
        if (term.length >= 2) source("contacts", false) { contactsAt(Uri.withAppendedPath(Contacts.CONTENT_FILTER_URI, Uri.encode(term)), signal) }
        if (term.length >= 3) source("files", false) { files(term, signal) }
        if (options.naming) {
            options.aliases.filterValues { it.startsWith(term, true) }.entries
                .sortedByDescending { it.value.equals(term, true) }.take(5).forEach { (id, name) ->
                    signal.throwIfCanceled()
                    if (none { it.id == id }) {
                    host.actionsMenu.resolve(id, signal)?.let { add(it.copy(detail = name)) }
                }
                }
        }
        if (!options.multi) source("web", false) {
            listOf(webResults(term))
        }
    }
}
