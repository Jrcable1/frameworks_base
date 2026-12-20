// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.rr.portal

import android.content.Context

/** Keep a short ordered list in the unlocked user's private storage. */
internal class PortalHistory(context: Context) {
    val limit = android.provider.Settings.System.getInt(
        context.contentResolver, "rr_portal_history_limit", 3).coerceIn(1, MAX)
    private val prefs = context.createCredentialProtectedStorageContext()
        .getSharedPreferences("portal_recent", Context.MODE_PRIVATE)

    fun read(): List<String> {
        val saved = (0 until MAX).mapNotNull { prefs.getString("term_$it", null) }
        if (saved.size > limit) write(saved)
        return saved.take(limit)
    }

    fun write(terms: List<String>) {
        val edit = prefs.edit().clear()
        terms.take(limit).forEachIndexed { index, term -> edit.putString("term_$index", term) }
        edit.apply()
    }

    companion object {
        private const val MAX = 10

        fun promote(previous: List<String>, input: String, limit: Int): List<String> {
            val term = input.trim()
            if (term.isEmpty()) return previous.take(limit)
            return (listOf(term) + previous.filterNot { it.equals(term, ignoreCase = true) })
                .take(limit.coerceIn(1, MAX))
        }
    }
}
