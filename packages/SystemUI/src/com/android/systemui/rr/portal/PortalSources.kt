// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.rr.portal

import android.app.SearchManager
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Intent
import android.content.pm.LauncherApps
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Process
import android.provider.ContactsContract.Contacts
import android.provider.MediaStore
import android.provider.Settings
import com.android.systemui.res.R

internal data class PortalResult(
    val title: String,
    val detail: String,
    val remember: Boolean = false,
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

    private fun target(label: String, detail: Int, intent: Intent) =
        PortalResult(label, host.getString(detail),
            remember = detail == R.string.portal_prefs || detail == R.string.portal_remixer
        ) { host.open(intent) }

    private fun settings(term: String): List<PortalResult> {
        val rows = mutableListOf<PortalResult>()
        fun setting(id: Int, action: String, words: String) {
            val label = host.getString(id)
            if (("$label $words").matchesPortal(term)) {
                rows += target(label, R.string.portal_prefs, Intent(action).setPackage("com.android.settings"))
            }
        }
        fun remix(id: Int, section: String, key: String, words: String) {
            val label = host.getString(id)
            if (("$label $words $section remixer").matchesPortal(term)) {
                rows += target(label, R.string.portal_remixer, portalDestination(section, key))
            }
        }
        if ("remixer customization".matchesPortal(term)) {
            rows += target(host.getString(R.string.portal_remixer), R.string.portal_prefs,
                Intent("com.resurrection.settings.REMIXER").setPackage("com.android.settings"))
        }
        setting(R.string.portal_wifi, Settings.ACTION_WIFI_SETTINGS, "internet wifi networks")
        setting(R.string.portal_bt, Settings.ACTION_BLUETOOTH_SETTINGS, "devices headphones")
        setting(R.string.portal_battery, Intent.ACTION_POWER_USAGE_SUMMARY, "power graph temperature")
        setting(R.string.portal_display, Settings.ACTION_DISPLAY_SETTINGS, "brightness refresh rate rotation")
        setting(R.string.portal_sound, Settings.ACTION_SOUND_SETTINGS, "volume audio")
        setting(R.string.portal_net, Settings.ACTION_WIRELESS_SETTINGS, "data hotspot mobile")
        setting(R.string.portal_air, Settings.ACTION_AIRPLANE_MODE_SETTINGS, "flight")
        setting(R.string.portal_about, Settings.ACTION_DEVICE_INFO_SETTINGS, "device model build")
        setting(R.string.portal_storage, Settings.ACTION_INTERNAL_STORAGE_SETTINGS, "disk space")
        setting(R.string.portal_notifs, Settings.ACTION_NOTIFICATION_SETTINGS, "alerts")
        setting(R.string.portal_access, Settings.ACTION_ACCESSIBILITY_SETTINGS, "talkback")
        setting(R.string.portal_location, Settings.ACTION_LOCATION_SOURCE_SETTINGS, "gps")
        setting(R.string.portal_apps, Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS, "manage applications")
        setting(R.string.portal_privacy, Settings.ACTION_PRIVACY_SETTINGS, "permissions")
        setting(R.string.portal_date, Settings.ACTION_DATE_SETTINGS, "timezone")
        setting(R.string.portal_security, Settings.ACTION_SECURITY_SETTINGS, "fingerprint unlock")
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
        return rows.sortedBy { !it.title.startsWith(term, true) }.take(8)
    }

    private fun applications(term: String, signal: CancellationSignal): List<PortalResult> {
        val launcher = host.getSystemService(LauncherApps::class.java) ?: return emptyList()
        val installed = apps ?: launcher.getActivityList(null, Process.myUserHandle()).map { info ->
            signal.throwIfCanceled()
            val component = info.componentName
            PortalResult(info.label.toString(), host.getString(R.string.portal_app), remember = true) {
                launcher.startMainActivity(component, Process.myUserHandle(), null, null)
            }
        }.also { if (!signal.isCanceled) apps = it }
        return installed.filter { it.title.matchesPortal(term) }
            .sortedBy { !it.title.startsWith(term, true) }.take(5)
    }

    private fun contacts(term: String, signal: CancellationSignal): List<PortalResult> = buildList {
        val filter = Uri.withAppendedPath(Contacts.CONTENT_FILTER_URI, Uri.encode(term))
        val args = Bundle().apply { putInt(ContentResolver.QUERY_ARG_LIMIT, 4) }
        resolver.query(filter, arrayOf(Contacts._ID, Contacts.DISPLAY_NAME), args, signal)?.use {
            while (size < 4 && it.moveToNext()) {
                signal.throwIfCanceled()
                val name = it.getString(1) ?: continue
                val uri = ContentUris.withAppendedId(Contacts.CONTENT_URI, it.getLong(0))
                add(target(name, R.string.portal_contact, Intent(Intent.ACTION_VIEW, uri)))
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
                add(target(name, R.string.portal_file, intent))
            }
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
        if (term.length >= 2) source("contacts", false) { contacts(term, signal) }
        if (term.length >= 3) source("files", false) { files(term, signal) }
        source("web", false) {
            listOf(target(term, R.string.portal_web,
                Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, term)))
        }
    }
}
