// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.rr.portal

import android.content.ComponentName
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.LauncherApps.ShortcutQuery
import android.net.Uri
import android.os.CancellationSignal
import android.os.Process
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.Settings
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Launch
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.filled.*
import com.android.systemui.res.R

internal class PortalActions(private val host: PortalActivity, private val sources: PortalSources) {
    private val launcher get() = host.getSystemService(LauncherApps::class.java)
    private val user get() = Process.myUserHandle()
    private val options get() = host.options

    fun supports(row: PortalResult) = row.id.isNotEmpty() && (
        options.pinning || options.naming ||
            row.id.startsWith("app:") && (options.appActions || options.shortcuts) ||
            row.id.startsWith("contact:") && options.contactActions)

    fun resolve(id: String, signal: CancellationSignal): PortalResult? {
        signal.throwIfCanceled()
        val key = id.substringAfter(':')
        return try {
            when (id.substringBefore(':')) {
                "setting" -> if (sources.enabled("settings", true))
                    sources.settings("").find { it.id == id } else null
                "app" -> {
                    val c = ComponentName.unflattenFromString(key) ?: return null
                    if (!sources.enabled("apps", true) || c.packageName in options.hidden) return null
                    val la = launcher ?: return null
                    la.getActivityList(c.packageName, user).find { it.componentName == c }
                        ?.let { sources.app(la, it) }
                }
                "shortcut" -> {
                    val pkg = key.substringBefore(':')
                    if (!options.shortcuts || !sources.enabled("apps", true) || pkg in options.hidden)
                        return null
                    shortcuts(pkg, key.substringAfter(':')).firstOrNull()
                }
                "dial", "sms", "email" -> {
                    if (!options.contactActions || !sources.enabled("contacts")) return null
                    val parent = resolve("contact:" + key.substringAfter(':'), signal) ?: return null
                    menu(parent, signal).find { it.id == id }
                }
                "contact" -> {
                    if (!sources.enabled("contacts")) return null
                    val uri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_LOOKUP_URI,
                        Uri.encode(key))
                    sources.contactsAt(uri, signal).firstOrNull { it.id == id }
                }
                else -> null
            }
        } catch (e: RuntimeException) {
            signal.throwIfCanceled()
            null
        }
    }

    private fun shortcuts(pkg: String, id: String? = null): List<PortalResult> {
        val la = launcher ?: return emptyList()
        if (!la.hasShortcutHostPermission()) return emptyList()
        val request = ShortcutQuery().setPackage(pkg).setQueryFlags(
            ShortcutQuery.FLAG_MATCH_MANIFEST or ShortcutQuery.FLAG_MATCH_DYNAMIC)
        if (id != null) request.setShortcutIds(listOf(id))
        return la.getShortcuts(request, user).orEmpty()
            .filter { it.isEnabled && it.userHandle == user && it.`package` == pkg }
            .sortedBy { it.rank }.take(12).map { info ->
                PortalResult(info.shortLabel?.toString().orEmpty(), host.getString(R.string.portal_shortcut),
                    id = "shortcut:$pkg:${info.id}", symbol = Icons.AutoMirrored.Filled.Launch,
                    loadIcon = { dpi -> la.getShortcutBadgedIconDrawable(info, dpi) }) {
                    la.startShortcut(pkg, info.id, null, null, user)
                }
            }
    }

    fun menu(row: PortalResult, signal: CancellationSignal): List<PortalResult> = buildList {
        if (row.id.startsWith("contact:") && options.contactActions) {
            val uri = ContactsContract.Data.CONTENT_URI
            val columns = arrayOf(ContactsContract.Data.MIMETYPE, ContactsContract.Data.DATA1,
                ContactsContract.Data._ID)
            val selection = "contact_id=? AND mimetype IN (?,?)"
            val args = arrayOf(row.contactId.toString(), Phone.CONTENT_ITEM_TYPE, Email.CONTENT_ITEM_TYPE)
            host.contentResolver.query(uri, columns, selection, args, null, signal)?.use { c ->
                val seen = mutableSetOf<String>()
                while (c.moveToNext() && seen.size < 8) {
                    signal.throwIfCanceled()
                    val value = c.getString(1)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                    if (!seen.add(value)) continue
                    val key = c.getLong(2).toString() + ":" + row.id.substringAfter(':')
                    if (c.getString(0) == Phone.CONTENT_ITEM_TYPE) {
                        add(PortalResult(host.getString(R.string.portal_dial), value,
                            id = "dial:$key", symbol = Icons.Filled.Call) {
                            host.open(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", value, null)))
                        })
                        add(PortalResult(host.getString(R.string.portal_sms), value,
                            id = "sms:$key", symbol = Icons.AutoMirrored.Filled.Message) {
                            host.open(Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", value, null)))
                        })
                    } else {
                        add(PortalResult(host.getString(R.string.portal_email), value,
                            id = "email:$key", symbol = Icons.Filled.Email) {
                            host.open(Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", value, null)))
                        })
                    }
                }
            }
        }
        if (!row.id.startsWith("app:")) return@buildList
        val pkg = row.id.substringAfter(':').substringBefore('/')
        if (options.shortcuts) {
            try { addAll(shortcuts(pkg)) } catch (_: RuntimeException) { signal.throwIfCanceled() }
        }
        if (!options.appActions) return@buildList
        val uri = Uri.fromParts("package", pkg, null)
        val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)
        fun destination(label: Int, intent: Intent) {
            val target = intent.resolveActivityInfo(host.packageManager, 0)
            if (target?.exported != true || target.applicationInfo.flags and
                android.content.pm.ApplicationInfo.FLAG_SYSTEM == 0) return
            intent.setClassName(target.packageName, target.name)
            add(PortalResult(host.getString(label), row.title, symbol = Icons.Filled.Settings) {
                host.open(intent)
            })
        }
        destination(R.string.portal_info, details)
        destination(R.string.portal_permissions, Intent("android.intent.action.MANAGE_APP_PERMISSIONS")
            .putExtra(Intent.EXTRA_PACKAGE_NAME, pkg))
        destination(R.string.portal_battery, Intent("android.settings.VIEW_ADVANCED_POWER_USAGE_DETAIL", uri))
        destination(R.string.portal_storage, Intent("com.android.settings.APP_STORAGE_SETTINGS", uri))
        destination(R.string.portal_notifs, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, pkg))
    }
}
