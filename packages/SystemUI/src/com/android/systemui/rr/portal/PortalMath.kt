// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.rr.portal

import java.math.BigDecimal
import java.math.MathContext

/** Small input grammar. Never pass user text to a scripting engine or shell. */
internal object PortalMath {
    private val expression =
        Regex("""([+-]?\d{1,18}(?:\.\d{1,12})?)\s*([-+*/×÷])\s*([+-]?\d{1,18}(?:\.\d{1,12})?)\s*=?""")
    private val timer = Regex("""timer\s+(\d{1,5})\s*(s|sec|m|min|h|hr)""", RegexOption.IGNORE_CASE)

    fun seconds(input: String): Int? {
        val (value, unit) = timer.matchEntire(input)?.destructured ?: return null
        val multiplier = when (unit.lowercase().first()) {
            'h' -> 3600
            'm' -> 60
            else -> 1
        }
        return (value.toInt() * multiplier).takeIf { it in 1..86400 }
    }

    fun calculate(input: String): String? {
        val (left, op, right) = expression.matchEntire(input)?.destructured ?: return null
        val a = BigDecimal(left)
        val b = BigDecimal(right)
        return when (op) {
            "+" -> a + b
            "-" -> a - b
            "*", "×" -> a * b
            else -> if (b.signum() == 0) return null else a.divide(b, MathContext.DECIMAL64)
        }.stripTrailingZeros().toPlainString()
    }
}
