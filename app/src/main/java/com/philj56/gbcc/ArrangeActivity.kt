/*
 * Copyright (C) 2019-2020 Philip Jones
 *
 * Licensed under the MIT License.
 * See either the LICENSE file, or:
 *
 * https://opensource.org/licenses/MIT
 *
 */

package com.philj56.gbcc

import android.annotation.SuppressLint
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.preference.PreferenceManager
import com.google.android.material.slider.Slider
import com.philj56.gbcc.databinding.ActivityArrangeBinding
import kotlin.math.log
import kotlin.math.min
import kotlin.math.pow

class ArrangeActivity : BaseActivity() {
    companion object {
        private const val STATE_GBA_MODE = "gba_mode"
    }

    private val scaleFactorRange : Float = 2f

    private lateinit var prefs : SharedPreferences
    private lateinit var binding: ActivityArrangeBinding
    private var gbaMode = false
    private var defaultTurboThumbTint: ColorStateList? = null
    private var defaultTurboTrackTint: ColorStateList? = null

    private fun isGbcSkin(): Boolean = when (prefs.getString("skin", "auto")) {
        "dmg" -> false
        "gbc" -> true
        else -> true
    }

    private fun resetStandardButtonAppearance() {
        binding.dpad.dpadBackground.clearColorFilter()
        binding.buttonA.setImageResource(R.drawable.ic_button_ab)
        binding.buttonB.setImageResource(R.drawable.ic_button_ab)
        binding.buttonStart.setImageResource(R.drawable.ic_button_startselect)
        binding.buttonSelect.setImageResource(R.drawable.ic_button_startselect)
        binding.buttonStart.rotation = 0f
        binding.buttonSelect.rotation = 0f
        binding.turboToggleLayout.turboToggle.thumbTintList = defaultTurboThumbTint
        binding.turboToggleLayout.turboToggle.trackTintList = defaultTurboTrackTint

        arrayOf(
            binding.screenBorderTop,
            binding.screenBorderBottom,
            binding.screenBorderLeft,
            binding.screenBorderRight
        ).forEach { it.clearColorFilter() }

        if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) {
            val px = (resources.displayMetrics.density + 0.5f).toInt()
            binding.bottomLeftCorner.layoutParams.apply {
                width = 0
                height = 32 * px
            }
            binding.bottomRightCorner.layoutParams.apply {
                width = 0
                height = 32 * px
            }
            binding.bottomLeftCorner.requestLayout()
            binding.bottomRightCorner.requestLayout()
        }
    }

    private fun updateLayout(gbc: Boolean) {
        resetStandardButtonAppearance()

        val bgColor = when (gbc) {
            true -> when (prefs.getString("color", "Teal")) {
                "Berry" -> R.color.gbcBerry
                "Dandelion" -> R.color.gbcDandelion
                "Grape" -> R.color.gbcGrape
                "Kiwi" -> R.color.gbcKiwi
                "Teal" -> R.color.gbcTeal
                else -> R.color.gbcTeal
            }
            false -> when (prefs.getString("dmg_color", "Light")) {
                "Light" -> R.color.dmgLightBackground
                "Dark" -> R.color.dmgDarkBackground
                else -> R.color.dmgLightBackground
            }
        }
        window.setBackgroundDrawableResource(bgColor)

        if (!gbc) {
            val screenBorderColor: Int
            val theme = prefs.getString("dmg_color", "Light")
            if (theme == "Dark") {
                screenBorderColor = ContextCompat.getColor(this, R.color.dmgDarkScreenBorder)
                binding.dpad.dpadBackground.setColorFilter(
                    ContextCompat.getColor(this, R.color.dmgDarkDpad),
                    android.graphics.PorterDuff.Mode.SRC_IN
                )

                binding.buttonA.setImageResource(R.drawable.ic_button_ab_dmg_dark_selector)
                binding.buttonB.setImageResource(R.drawable.ic_button_ab_dmg_dark_selector)

                binding.buttonStart.setImageResource(R.drawable.ic_button_startselect_dmg_dark_selector)
                binding.buttonSelect.setImageResource(R.drawable.ic_button_startselect_dmg_dark_selector)

                binding.turboToggleLayout.turboToggle.thumbTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.dmgDarkToggleThumb))
                binding.turboToggleLayout.turboToggle.trackTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.dmgDarkToggleTrack))
            } else {
                screenBorderColor = ContextCompat.getColor(this, R.color.dmgLightScreenBorder)
                binding.buttonA.setImageResource(R.drawable.ic_button_ab_dmg_selector)
                binding.buttonB.setImageResource(R.drawable.ic_button_ab_dmg_selector)

                binding.buttonStart.setImageResource(R.drawable.ic_button_startselect_dmg_selector)
                binding.buttonSelect.setImageResource(R.drawable.ic_button_startselect_dmg_selector)
            }

            binding.buttonStart.rotation = -45f
            binding.buttonSelect.rotation = -45f

            val borders = arrayOf(
                binding.screenBorderTop,
                binding.screenBorderBottom,
                binding.screenBorderLeft,
                binding.screenBorderRight
            )

            borders.forEach {
                it.setColorFilter(
                    screenBorderColor,
                    android.graphics.PorterDuff.Mode.SRC_IN
                )
            }

            if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) {
                val px = (resources.displayMetrics.density + 0.5f).toInt()

                binding.bottomLeftCorner.layoutParams.apply {
                    width = 16 * px
                    height = width
                }

                binding.bottomRightCorner.layoutParams.apply {
                    width = 64 * px
                    height = width
                }
                binding.bottomLeftCorner.requestLayout()
                binding.bottomRightCorner.requestLayout()
            }
        }
    }

    private fun applySystemMode() {
        if (gbaMode) {
            resetStandardButtonAppearance()
            val bgColor = when (prefs.getString("gba_color", "Indigo")) {
                "Indigo" -> R.color.gbaIndigo
                "Glacier" -> R.color.gbaGlacier
                "Platinum" -> R.color.gbaPlatinum
                "Black" -> R.color.gbaBlack
                "Spice" -> R.color.gbaSpice
                else -> R.color.gbaIndigo
            }
            window.setBackgroundDrawableResource(bgColor)
            binding.screen.setAspectRatio(240, 160)
            binding.buttonL.visibility = View.VISIBLE
            binding.buttonR.visibility = View.VISIBLE
            binding.sliders.lrSlider.visibility = View.VISIBLE
            binding.sliders.lrSliderLabel.visibility = View.VISIBLE
            binding.toggleSystemMode.setText(R.string.arrange_mode_gba)
        } else {
            binding.screen.setAspectRatio(160, 144)
            binding.buttonL.visibility = View.GONE
            binding.buttonR.visibility = View.GONE
            binding.sliders.lrSlider.visibility = View.GONE
            binding.sliders.lrSliderLabel.visibility = View.GONE
            binding.toggleSystemMode.setText(R.string.arrange_mode_gb)
            updateLayout(isGbcSkin())
        }
        applyArrangeScreenBounds()
    }

    private fun applyArrangeScreenBounds() {
        val aspectW = if (gbaMode) 240 else 160
        val aspectH = if (gbaMode) 160 else 144
        ScreenLayoutHelper.applyScreenBounds(
            screen = binding.screen,
            containerWidth = binding.layout.width,
            containerHeight = binding.layout.height,
            aspectWidth = aspectW,
            aspectHeight = aspectH,
            isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        )
    }

    private fun loadTranslations() {
        binding.buttonA.translationX = prefs.getFloat(getString(R.string.a_offset_x_key), 0f)
        binding.buttonA.translationY = prefs.getFloat(getString(R.string.a_offset_y_key), 0f)
        binding.buttonB.translationX = prefs.getFloat(getString(R.string.b_offset_x_key), 0f)
        binding.buttonB.translationY = prefs.getFloat(getString(R.string.b_offset_y_key), 0f)
        binding.buttonStart.translationX = prefs.getFloat(getString(R.string.start_offset_x_key), 0f)
        binding.buttonStart.translationY = prefs.getFloat(getString(R.string.start_offset_y_key), 0f)
        binding.buttonSelect.translationX = prefs.getFloat(getString(R.string.select_offset_x_key), 0f)
        binding.buttonSelect.translationY = prefs.getFloat(getString(R.string.select_offset_y_key), 0f)
        binding.dpad.root.translationX = prefs.getFloat(getString(R.string.dpad_offset_x_key), 0f)
        binding.dpad.root.translationY = prefs.getFloat(getString(R.string.dpad_offset_y_key), 0f)
        binding.turboToggleLayout.root.translationX = prefs.getFloat(getString(R.string.turbo_offset_x_key), 0f)
        binding.turboToggleLayout.root.translationY = prefs.getFloat(getString(R.string.turbo_offset_y_key), 0f)
        binding.buttonL.translationX = prefs.getFloat(getString(R.string.l_offset_x_key), 0f)
        binding.buttonL.translationY = prefs.getFloat(getString(R.string.l_offset_y_key), 0f)
        binding.buttonR.translationX = prefs.getFloat(getString(R.string.r_offset_x_key), 0f)
        binding.buttonR.translationY = prefs.getFloat(getString(R.string.r_offset_y_key), 0f)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        delegate.localNightMode = AppCompatDelegate.MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).let {
            // Hide system bars
            it.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            it.hide(WindowInsetsCompat.Type.systemBars())
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        super.onCreate(savedInstanceState)

        prefs = PreferenceManager.getDefaultSharedPreferences(this)
        requestedOrientation = prefs.getString("orientation", "-1")?.toInt() ?: -1
        gbaMode = savedInstanceState?.getBoolean(STATE_GBA_MODE, false) ?: false

        binding = ActivityArrangeBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.layout.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            applyArrangeScreenBounds()
        }

        defaultTurboThumbTint = binding.turboToggleLayout.turboToggle.thumbTintList
        defaultTurboTrackTint = binding.turboToggleLayout.turboToggle.trackTintList

        hideNavigation()

        if (prefs.getBoolean("grid_snap", true)) {
            val minDim =
                min(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
            val gridSize = minDim / 18
            val gridBase = minDim / 2
            binding.buttonA.gridSize = gridSize
            binding.buttonA.gridBase = gridBase
            binding.buttonB.gridSize = gridSize
            binding.buttonB.gridBase = gridBase
            binding.buttonStart.gridSize = gridSize
            binding.buttonStart.gridBase = gridBase
            binding.buttonSelect.gridSize = gridSize
            binding.buttonSelect.gridBase = gridBase
            binding.dpad.root.gridSize = gridSize
            binding.dpad.root.gridBase = gridBase
            binding.turboToggleLayout.root.gridSize = gridSize
            binding.turboToggleLayout.root.gridBase = gridBase
            binding.buttonL.gridSize = gridSize
            binding.buttonL.gridBase = gridBase
            binding.buttonR.gridSize = gridSize
            binding.buttonR.gridBase = gridBase
        }

        binding.placeholderTouchTarget.setOnTouchListener { v, _ ->
            // This shouldn't be needed, but Android
            // seems to act strangely when the root view is touched
            // and ignores any further touches.
            if (v != binding.placeholderTouchTarget) {
                return@setOnTouchListener false
            }
            return@setOnTouchListener true
        }

        binding.resetLayout.setOnClickListener { resetLayout() }
        binding.resetSizes.setOnClickListener { resetSizes() }
        binding.toggleSystemMode.setOnClickListener {
            gbaMode = !gbaMode
            applySystemMode()
        }

        binding.sliders.abSlider.addOnChangeListener { slider, value, fromUser -> onValueChange(slider, value, fromUser) }
        binding.sliders.startSelectSlider.addOnChangeListener { slider, value, fromUser -> onValueChange(slider, value, fromUser) }
        binding.sliders.dpadSlider.addOnChangeListener { slider, value, fromUser -> onValueChange(slider, value, fromUser) }
        binding.sliders.lrSlider.addOnChangeListener { slider, value, fromUser -> onValueChange(slider, value, fromUser) }

        if (!prefs.getBoolean("show_turbo", false)) {
            binding.turboToggleLayout.root.visibility = View.GONE
            binding.turboToggleLayout.turboToggle.visibility = View.GONE
        }

        loadTranslations()
        applySystemMode()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_GBA_MODE, gbaMode)
    }

    override fun onResume() {
        super.onResume()
        binding.sliders.abSlider.value = sizeToValue(prefs.getFloat(getString(R.string.a_scale_key), 1f))
        binding.sliders.startSelectSlider.value = sizeToValue(prefs.getFloat(getString(R.string.start_scale_key), 1f))
        binding.sliders.dpadSlider.value = sizeToValue(prefs.getFloat(getString(R.string.dpad_scale_key), 1f))
        val lrScale = prefs.getFloat(getString(R.string.l_scale_key), 1f)
        binding.sliders.lrSlider.value = sizeToValue(lrScale)
        binding.buttonL.scaleX = lrScale
        binding.buttonL.scaleY = lrScale
        binding.buttonR.scaleX = lrScale
        binding.buttonR.scaleY = lrScale
    }

    override fun onPause() {
        prefs.edit {
            putFloat(getString(R.string.a_scale_key), binding.buttonA.scaleX)
            putFloat(getString(R.string.b_scale_key), binding.buttonB.scaleX)
            putFloat(getString(R.string.start_scale_key), binding.buttonStart.scaleX)
            putFloat(getString(R.string.select_scale_key), binding.buttonSelect.scaleX)
            putFloat(getString(R.string.dpad_scale_key), binding.dpad.root.scaleX)
            putFloat(getString(R.string.turbo_scale_key), binding.turboToggleLayout.root.scaleX)
            putFloat(getString(R.string.l_scale_key), binding.buttonL.scaleX)
            putFloat(getString(R.string.r_scale_key), binding.buttonR.scaleX)

            putFloat(getString(R.string.a_offset_x_key), binding.buttonA.translationX)
            putFloat(getString(R.string.a_offset_y_key), binding.buttonA.translationY)
            putFloat(getString(R.string.b_offset_x_key), binding.buttonB.translationX)
            putFloat(getString(R.string.b_offset_y_key), binding.buttonB.translationY)
            putFloat(getString(R.string.start_offset_x_key), binding.buttonStart.translationX)
            putFloat(getString(R.string.start_offset_y_key), binding.buttonStart.translationY)
            putFloat(getString(R.string.select_offset_x_key), binding.buttonSelect.translationX)
            putFloat(getString(R.string.select_offset_y_key), binding.buttonSelect.translationY)
            putFloat(getString(R.string.dpad_offset_x_key), binding.dpad.root.translationX)
            putFloat(getString(R.string.dpad_offset_y_key), binding.dpad.root.translationY)
            putFloat(getString(R.string.turbo_offset_x_key), binding.turboToggleLayout.root.translationX)
            putFloat(getString(R.string.turbo_offset_y_key), binding.turboToggleLayout.root.translationY)
            putFloat(getString(R.string.l_offset_x_key), binding.buttonL.translationX)
            putFloat(getString(R.string.l_offset_y_key), binding.buttonL.translationY)
            putFloat(getString(R.string.r_offset_x_key), binding.buttonR.translationX)
            putFloat(getString(R.string.r_offset_y_key), binding.buttonR.translationY)
            apply()
        }
        super.onPause()
    }

    private fun resetSizes() {
        binding.sliders.abSlider.value = 0.5F
        binding.sliders.startSelectSlider.value = 0.5F
        binding.sliders.dpadSlider.value = 0.5F
        binding.sliders.lrSlider.value = 0.5F
        binding.turboToggleLayout.root.scaleX = 1f
        binding.turboToggleLayout.root.scaleY = 1f
    }

    private fun resetLayout() {
        binding.buttonA.translationX = 0f
        binding.buttonA.translationY = 0f
        binding.buttonB.translationX = 0f
        binding.buttonB.translationY = 0f
        binding.buttonStart.translationX = 0f
        binding.buttonStart.translationY = 0f
        binding.buttonSelect.translationX = 0f
        binding.buttonSelect.translationY = 0f
        binding.dpad.root.translationX = 0f
        binding.dpad.root.translationY = 0f
        binding.turboToggleLayout.root.translationX = 0f
        binding.turboToggleLayout.root.translationY = 0f
        binding.buttonL.translationX = 0f
        binding.buttonL.translationY = 0f
        binding.buttonR.translationX = 0f
        binding.buttonR.translationY = 0f
    }

    private fun valueToSize(value: Float) : Float {
        val t : Float = value * 2 - 1f
        return scaleFactorRange.pow(t)
    }

    private fun sizeToValue(size: Float) : Float {
        val t : Float = log(size, scaleFactorRange)
        return (t + 1f) / 2
    }

    @Suppress("UNUSED_PARAMETER")
    private fun onValueChange(slider: Slider, value: Float, fromUser: Boolean) {
        val scale = valueToSize(value)
        when (slider.id) {
            R.id.abSlider -> {
                binding.buttonA.scaleX = scale
                binding.buttonA.scaleY = scale
                binding.buttonB.scaleX = scale
                binding.buttonB.scaleY = scale
            }

            R.id.startSelectSlider -> {
                binding.buttonStart.scaleX = scale
                binding.buttonStart.scaleY = scale
                binding.buttonSelect.scaleX = scale
                binding.buttonSelect.scaleY = scale
            }

            R.id.dpadSlider -> {
                binding.dpad.root.scaleX = scale
                binding.dpad.root.scaleY = scale
            }

            R.id.lrSlider -> {
                binding.buttonL.scaleX = scale
                binding.buttonL.scaleY = scale
                binding.buttonR.scaleX = scale
                binding.buttonR.scaleY = scale
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideNavigation()
        }
    }

    private fun hideNavigation() {
        @Suppress("Deprecation")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.hide(
                WindowInsets.Type.statusBars()
                    or WindowInsets.Type.navigationBars())
        } else {
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
        }
    }
}

