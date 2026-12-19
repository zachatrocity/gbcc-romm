package com.philj56.gbcc

import android.view.View
import android.view.ViewGroup
import kotlin.math.min
import kotlin.math.roundToInt

object ScreenLayoutHelper {
    data class Dimensions(val width: Int, val height: Int)

    /**
     * Computes the largest aspect-preserving screen size that fits inside [availWidth] x [availHeight].
     * When [integerScale] is true (used for 160x144 GB/GBC), prefers integer multiples of the native
     * resolution if at least 1x fits.
     */
    fun computeScreenSize(
        availWidth: Int,
        availHeight: Int,
        aspectWidth: Int,
        aspectHeight: Int,
        integerScale: Boolean
    ): Dimensions {
        val safeW = availWidth.coerceAtLeast(1)
        val safeH = availHeight.coerceAtLeast(1)
        if (integerScale) {
            val scale = min(safeW / aspectWidth, safeH / aspectHeight)
            if (scale > 0) {
                return Dimensions(aspectWidth * scale, aspectHeight * scale)
            }
        }
        val fScale = min(safeW.toFloat() / aspectWidth, safeH.toFloat() / aspectHeight)
        return Dimensions(
            (aspectWidth * fScale).roundToInt().coerceAtLeast(1),
            (aspectHeight * fScale).roundToInt().coerceAtLeast(1)
        )
    }

    /**
     * Applies exact aspect-preserving dimensions to [screen] based on its container [containerWidth] x
     * [containerHeight] and margins, ensuring ConstraintLayout never collapses the view to raw pixels
     * and never lets controls overlap the screen bezel.
     */
    fun applyScreenBounds(
        screen: View,
        containerWidth: Int,
        containerHeight: Int,
        aspectWidth: Int,
        aspectHeight: Int,
        isLandscape: Boolean
    ) {
        if (containerWidth <= 0 || containerHeight <= 0) return
        val lp = screen.layoutParams as? ViewGroup.MarginLayoutParams ?: return

        val availW = (containerWidth - lp.marginStart - lp.marginEnd).coerceAtLeast(1)
        val availH = if (isLandscape) {
            (containerHeight - lp.topMargin - lp.bottomMargin).coerceAtLeast(1)
        } else {
            val maxPortraitH = (containerHeight * 0.48f).roundToInt() - lp.topMargin
            maxPortraitH.coerceAtLeast(1)
        }

        val integerScale = (aspectWidth == 160 && aspectHeight == 144)
        val dims = computeScreenSize(availW, availH, aspectWidth, aspectHeight, integerScale)
        if (lp.width != dims.width || lp.height != dims.height) {
            val apply = {
                val currentLp = screen.layoutParams as? ViewGroup.MarginLayoutParams
                if (currentLp != null && (currentLp.width != dims.width || currentLp.height != dims.height)) {
                    currentLp.width = dims.width
                    currentLp.height = dims.height
                    screen.layoutParams = currentLp
                }
            }
            if (screen.isInLayout) {
                screen.post(apply)
            } else {
                apply()
            }
        }
    }
}
