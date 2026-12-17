// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.rr.portal

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.*
import org.json.JSONArray
import org.json.JSONObject

internal object PortalMatching {
    // Scan word boundaries without building lists or running a regex for every app.
    fun initials(label: String, query: String): Boolean {
        if (query.length < 2) return false
        val letters = if (' ' in query) query.filterNot { it.isWhitespace() } else query
        if (letters.length !in 2..12) return false
        if (letters.equals("fb", true) && label.equals("Facebook", true)) return true
        var previous = ' '
        var index = 0
        var prefix = true
        var last = ' '
        for (ch in label) {
            if (ch.isLetterOrDigit() && (!previous.isLetterOrDigit() ||
                    (previous.isLowerCase() && ch.isUpperCase()))) {
                if (index == 0 && !ch.equals(letters[0], true)) return false
                if (index < letters.length && !ch.equals(letters[index], true)) prefix = false
                index++
                if (prefix && index == letters.length) return true
                if (!prefix && letters.length > 2) return false
                last = ch
            }
            previous = ch
        }
        return letters.length == 2 && index > 1 && last.equals(letters.last(), true)
    }

    fun sorted(rows: List<PortalResult>, term: String, counts: Map<String, Int>,
        aliases: Map<String, String>, abbreviate: Boolean): List<PortalResult> =
        rows.sortedWith(compareBy<PortalResult> {
            when {
                it.title.equals(term, true) || aliases[it.id]?.equals(term, true) == true -> 0
                abbreviate && initials(it.title, term) -> 1
                else -> 2
            }
        }.thenByDescending { counts[it.id] ?: 0 }.thenByDescending { it.title.startsWith(term, true) })
}

internal enum class PortalProvider(val label: String, val url: String, val param: String,
    val pkg: String? = null) {
    GOOGLE("Google", "https://www.google.com/search", "q"),
    YOUTUBE("YouTube", "https://www.youtube.com/results", "search_query", "com.google.android.youtube"),
    MAPS("Maps", "https://www.google.com/maps/search/?api=1", "query", "com.google.android.apps.maps"),
    PLAY("Play Store", "https://play.google.com/store/search?c=apps", "q", "com.android.vending"),
    REDDIT("Reddit", "https://www.reddit.com/search/", "q", "com.reddit.frontpage"),
    AMAZON("Amazon", "https://www.amazon.com/s", "k", "com.amazon.mShop.android.shopping"),
    DUCK("DuckDuckGo", "https://duckduckgo.com/", "q");

    fun open(host: PortalActivity, query: String) {
        val uri = Uri.parse(url).buildUpon().appendQueryParameter(param, query).build()
        val view = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
        val pm = host.packageManager
        if (pkg != null && view.setPackage(pkg).resolveActivity(pm) != null) {
            host.open(view)
        } else {
            host.open(view.setPackage(pm.getDefaultBrowserPackageNameAsUser(host.userId)))
        }
    }
}

/** Per-window preferences. Only stable destinations are retained, never arbitrary intents. */
internal class PortalPersonalization(private val host: PortalActivity, sources: PortalSources) {
    val initials = sources.enabled("initials", true)
    val contactActions = sources.enabled("contact_actions", true)
    val suggestions = sources.enabled("history", true)
    val multi = sources.enabled("providers")
    val shortcuts = sources.enabled("shortcuts")
    val appActions = sources.enabled("app_actions", true)
    val learning = sources.enabled("ranking")
    val naming = sources.enabled("aliases")
    val pinning = sources.enabled("pins")
    val manageable get() = multi || learning || naming || pinning || hidden.isNotEmpty()
    private val prefs by lazy {
        host.createCredentialProtectedStorageContext()
            .getSharedPreferences("portal_personal", Context.MODE_PRIVATE)
    }

    var pins by mutableStateOf(emptyList<String>())
        private set
    var aliases by mutableStateOf(emptyMap<String, String>())
        private set
    var hidden by mutableStateOf(emptySet<String>())
        private set
    var counts by mutableStateOf(emptyMap<String, Int>())
        private set
    var providers by mutableStateOf(emptyList<PortalProvider>())
        private set
    var revision by mutableIntStateOf(0)
        private set

    private fun list(key: String): List<String> {
        val array = JSONArray(prefs.getString(key, "[]") ?: "[]")
        return List(array.length()) { array.getString(it) }
    }

    fun load() {
        // Corrupt or incompatible local preferences must never bring down SystemUI.
        try {
            restore()
        } catch (_: org.json.JSONException) {
            android.util.Log.w("Portal", "Invalid personalization data")
        }
    }

    private fun restore() {
        if (pinning) pins = list("pins").distinct().take(5)
        if (naming) {
            val map = JSONObject(prefs.getString("names", "{}") ?: "{}")
            aliases = map.keys().asSequence().associateWith { map.getString(it) }
        }
        hidden = prefs.getStringSet("hidden", emptySet()).orEmpty().toSet()
        if (learning) {
            val map = JSONObject(prefs.getString("counts", "{}") ?: "{}")
            counts = map.keys().asSequence().associateWith { map.optInt(it) }
        }
        if (multi) providers = if (prefs.contains("providers")) {
            list("providers").mapNotNull { id -> PortalProvider.entries.find { it.name == id } }
        } else PortalProvider.entries.take(4)
    }

    fun provider(item: PortalProvider, first: Boolean = false) {
        providers = when {
            first -> listOf(item) + (providers - item)
            item in providers -> providers - item
            else -> providers + item
        }
        prefs.edit().putString("providers", JSONArray(providers.map { it.name }).toString()).apply()
    }

    fun pin(id: String) {
        if (!pinning || id.isEmpty()) return
        pins = if (id in pins) pins - id else (pins + id).take(5)
        prefs.edit().putString("pins", JSONArray(pins).toString()).apply()
        revision++
    }

    fun alias(id: String, input: String) {
        if (!naming || id.isEmpty()) return
        val name = input.trim().take(40)
        aliases = (aliases - id).filterValues { !it.equals(name, true) } +
            if (name.isEmpty()) emptyMap() else mapOf(id to name)
        prefs.edit().putString("names", JSONObject(aliases).toString()).apply()
        revision++
    }

    fun hide(pkg: String) {
        hidden = if (pkg in hidden) hidden - pkg else hidden + pkg
        prefs.edit().putStringSet("hidden", hidden).apply()
        revision++
    }

    fun record(id: String) {
        if (!learning || !(id.startsWith("app:") || id.startsWith("setting:"))) return
        // Decay only on a selection. No timers, raw queries or usage stats.
        val next = linkedMapOf(id to ((counts[id] ?: 0) + 100))
        for ((key, score) in counts) {
            if (key != id && score > 1) next[key] = score * 9 / 10
        }
        counts = next.entries.sortedByDescending { it.value }.take(128).associate { it.toPair() }
        prefs.edit().putString("counts", JSONObject(counts).toString()).apply()
    }

    fun reset() {
        counts = emptyMap()
        prefs.edit().remove("counts").apply()
        revision++
    }
}
