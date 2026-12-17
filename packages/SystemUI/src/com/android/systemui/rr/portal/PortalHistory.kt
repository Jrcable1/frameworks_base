// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.rr.portal

import android.content.Context

/** Keep a short ordered list in the unlocked user's private storage. */
internal class PortalHistory(context: Context) {
    private val prefs = context.createCredentialProtectedStorageContext()
        .getSharedPreferences("portal_recent", Context.MODE_PRIVATE)

    fun read(): List<String> = (0 until LIMIT).mapNotNull { prefs.getString("term_$it", null) }

    fun write(terms: List<String>) {
        val edit = prefs.edit().clear()
        terms.take(LIMIT).forEachIndexed { index, term -> edit.putString("term_$index", term) }
        edit.apply()
    }

    companion object {
        private const val LIMIT = 3

        fun promote(previous: List<String>, input: String): List<String> {
            val term = input.trim()
            if (term.isEmpty()) return previous
            return (listOf(term) + previous.filterNot { it.equals(term, ignoreCase = true) })
                .take(LIMIT)
        }
    }
}
