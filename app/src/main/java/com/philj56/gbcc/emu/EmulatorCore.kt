/*
 * Copyright (C) 2019-2020 Philip Jones
 *
 * Licensed under the MIT License.
 * See either the LICENSE file, or:
 *
 * https://opensource.org/licenses/MIT
 *
 */

package com.philj56.gbcc.emu

import android.content.SharedPreferences
import java.nio.ByteBuffer

enum class EmulatorSystem(val width: Int, val height: Int, val refreshHz: Float) {
    DMG(160, 144, 59.7275f),
    GBC(160, 144, 59.7275f),
    GBA(240, 160, 59.7275f);

    companion object {
        fun fromFileName(path: String): EmulatorSystem {
            return when {
                path.endsWith(".gba", ignoreCase = true) -> GBA
                path.endsWith(".gbc", ignoreCase = true) -> GBC
                else -> DMG
            }
        }
    }
}

interface EmulatorCore {
    val system: EmulatorSystem

    fun chdir(dirName: String)
    fun checkRom(file: String): Boolean
    fun getErrorMessage(): String
    fun loadRom(
        file: String,
        sampleRate: Int,
        samplesPerBuffer: Int,
        saveDir: String,
        configFile: String?,
        cheatFile: String?,
        prefs: SharedPreferences
    ): Boolean
    fun quit()
    fun press(button: Int, pressed: Boolean)
    fun isPressed(button: Int): Boolean
    fun toggleTurbo(): Boolean
    fun toggleMenu()
    fun saveState(state: Int)
    fun loadState(state: Int)
    fun getOptions(): ByteArray
    fun setOptions(options: ByteArray)
    fun checkVibration(): Boolean
    fun checkError(): Boolean
    fun checkTurbo(): Boolean
    fun flushLogs()
    fun hasRumble(): Boolean
    fun hasAccelerometer(): Boolean
    fun isCamera(): Boolean
    fun supportsPrinter(): Boolean
    fun supportsInGlMenu(): Boolean
    fun initWindow()
    fun updateWindow()
    fun resizeWindow(width: Int, height: Int)
    fun destroyWindow()

    // GB/GBC-only hardware defaults
    fun updateAccelerometer(x: Float, y: Float) {}
    fun updateCamera(
        array: ByteBuffer,
        width: Int,
        height: Int,
        rotation: Int,
        rowStride: Int
    ) {}
    fun initialiseTileset(width: Int, height: Int, data: ByteArray) {}
    fun destroyTileset() {}
    fun setCameraImage(data: ByteArray) {}
    fun printerConnected(): Boolean = false
    fun shouldStartPrinting(): Boolean = false
    fun isPrinting(): Boolean = false
    fun updatePrinter(): Boolean = true
    fun getPrinterStrip(): ByteArray = ByteArray(0)
    fun resetPrinter() {}

    // GBA / external menu control defaults
    fun setPaused(paused: Boolean) {}
    fun reset() {}
    fun setShader(name: String) {}
    fun getShader(): String = ""
    fun setFrameBlending(enabled: Boolean) {}
    fun getFrameBlending(): Boolean = false
    fun setShowFps(enabled: Boolean) {}
    fun getShowFps(): Boolean = false
    fun getFps(): Float = 0f
    fun setTurboSpeed(speed: Float) {}
    fun getTurboSpeed(): Float = 0f
}
