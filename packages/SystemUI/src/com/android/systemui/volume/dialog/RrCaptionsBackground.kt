// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.volume.dialog

import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.TransitionDrawable
import android.widget.ImageButton
import com.android.systemui.res.R
import kotlin.math.roundToInt

/** The captions binder drives the same off/on transition as the stock panel. */
internal class RrCaptionsBackground private constructor(
    val accent: Int,
    layers: Array<Drawable>,
) : TransitionDrawable(layers) {
    init {
        // Both states occupy the same bounds, even when the first layer has insets.
        paddingMode = LayerDrawable.PADDING_MODE_STACK
    }

    companion object {
        /** Called with the panel's style on start, before the captions binder attaches. */
        fun applyTo(button: ImageButton, style: Int, vertical: Boolean) {
            val context = button.context
            val next = if (style in 1..9) {
                val accent = context.getColor(
                    if (style == 2) com.android.internal.R.color.materialColorPrimary
                    else android.R.color.system_primary_dark
                )
                val density = context.resources.displayMetrics.density
                val off = layer(style, accent, density, vertical, false)
                val on = layer(style, accent, density, vertical, true)
                RrCaptionsBackground(accent, arrayOf(off, on))
            } else {
                // Leave the inflated Android button alone unless a reused panel needs a reset.
                if (button.background !is RrCaptionsBackground) return
                context.getDrawable(
                    if (vertical) R.drawable.volume_dialog_captions_button_transition_bg
                    else R.drawable.volume_dialog_captions_button_transition_bg_horizontal
                )
            }
            // Background insets must not move the glyph or change horizontal layout padding.
            val left = button.paddingLeft
            val top = button.paddingTop
            val right = button.paddingRight
            val bottom = button.paddingBottom
            button.background = next
            button.setPadding(left, top, right, bottom)
        }

        private fun layer(
            style: Int, accent: Int, density: Float, vertical: Boolean, enabled: Boolean,
        ): Drawable {
            fun px(dp: Float) = (dp * density).roundToInt().coerceAtLeast(1)
            fun tint(alpha: Int) = (accent and 0x00ffffff) or (alpha shl 24)
            val inset = if (vertical) 4f else 8f
            val clear = Color.TRANSPARENT
            fun tile(
                radius: Float, fill: Int, stroke: Int = clear, width: Float = 1f,
                margin: Float = inset,
            ): Drawable {
                val shape = GradientDrawable().apply {
                    cornerRadius = density * radius
                    setColor(fill)
                    if (stroke != clear) setStroke(px(width), stroke)
                }
                return InsetDrawable(shape, px(margin))
            }
            // Follow the same style IDs and surface treatments as VolumeDialog.applyRrStyle.
            return when (style) {
                1 -> LayerDrawable(arrayOf( // Neon: static halo outside the hairline.
                    tile(15f, clear, tint(32), 3f, inset - 3f),
                    tile(13f, clear, tint(66), 2f, inset - 1.5f),
                    tile(12f, if (enabled) tint(52) else clear, accent, 1.5f),
                )).apply { paddingMode = LayerDrawable.PADDING_MODE_STACK }
                2 -> tile(32f, clear, if (enabled) tint(120) else clear) // Glass
                3 -> tile(32f, if (enabled) tint(64) else 0x1AFFFFFF) // Pill
                4 -> tile(8f, if (enabled) tint(54) else 0x1AFFFFFF, tint(112)) // Classic RR
                5 -> tile(10f, if (enabled) tint(62) else 0x1AFFFFFF) // Bento
                6 -> { // Shapes: opposite corners mirror the two axes of the control.
                    val large = 18f * density
                    val small = 5f * density
                    val shape = GradientDrawable().apply {
                        cornerRadii = floatArrayOf(large, large, small, small,
                            large, large, small, small)
                        setColor(if (enabled) tint(70) else 0x2EFFFFFF)
                    }
                    InsetDrawable(shape, px(inset))
                }
                7 -> tile(12f, clear, if (enabled) accent else tint(150)) // Blueprint
                8 -> tile(12f, if (enabled) tint(89) else 0xFF2A2120.toInt()) // Duo
                else -> tile(12f, 0xFF110D0C.toInt(), if (enabled) tint(110) else 0x14FFFFFF) // Soft
            }
        }
    }
}
