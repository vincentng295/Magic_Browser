package com.huskydg.vnptbrowser

import android.content.Context
import android.graphics.Color
import com.google.android.material.color.MaterialColors
import androidx.appcompat.R as AR
import com.google.android.material.R as MR

/** Material 3 palette resolved from the Activity's current theme (with Monet if the device supports it). */
class Palette(private val ctx: Context) {
    private fun c(attr: Int, fb: Int): Int = MaterialColors.getColor(ctx, attr, fb)

    val surface = c(MR.attr.colorSurface, Color.WHITE)
    val onSurface = c(MR.attr.colorOnSurface, Color.BLACK)
    val onSurfaceVariant = c(MR.attr.colorOnSurfaceVariant, Color.DKGRAY)
    val surfaceContainer = c(MR.attr.colorSurfaceContainer, surface)
    val surfaceContainerHigh = c(MR.attr.colorSurfaceContainerHigh, surfaceContainer)
    val surfaceContainerHighest = c(MR.attr.colorSurfaceContainerHighest, surfaceContainerHigh)
    val primary = c(AR.attr.colorPrimary, Color.BLUE)
    val onPrimary = c(MR.attr.colorOnPrimary, Color.WHITE)
    val primaryContainer = c(MR.attr.colorPrimaryContainer, primary)
    val onPrimaryContainer = c(MR.attr.colorOnPrimaryContainer, onPrimary)
    val secondaryContainer = c(MR.attr.colorSecondaryContainer, primaryContainer)
    val onSecondaryContainer = c(MR.attr.colorOnSecondaryContainer, onPrimaryContainer)
    val tertiaryContainer = c(MR.attr.colorTertiaryContainer, primaryContainer)
    val onTertiaryContainer = c(MR.attr.colorOnTertiaryContainer, onPrimaryContainer)
    val outlineVariant = c(MR.attr.colorOutlineVariant, Color.LTGRAY)
    val outline = c(MR.attr.colorOutline, Color.GRAY)
    val error = c(AR.attr.colorError, Color.RED)

    companion object {
        fun hex(c: Int) = String.format("#%06X", c and 0xFFFFFF)
    }
}
