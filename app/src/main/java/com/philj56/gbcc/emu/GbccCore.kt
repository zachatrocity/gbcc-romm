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

class GbccCore(override val system: EmulatorSystem) : EmulatorCore {

    override fun supportsPrinter(): Boolean = true
    override fun supportsInGlMenu(): Boolean = true

    override fun checkVibration(): Boolean = checkVibrationFun()
    override fun checkError(): Boolean = checkErrorFun()
    override fun checkTurbo(): Boolean = checkTurboFun()

    external override fun chdir(dirName: String)
    external override fun checkRom(file: String): Boolean
    external override fun getErrorMessage(): String
    external override fun loadRom(
        file: String,
        sampleRate: Int,
        samplesPerBuffer: Int,
        saveDir: String,
        configFile: String?,
        cheatFile: String?,
        prefs: SharedPreferences
    ): Boolean
    external override fun quit()
    external override fun press(button: Int, pressed: Boolean)
    external override fun isPressed(button: Int): Boolean
    external override fun toggleTurbo(): Boolean
    external override fun toggleMenu()
    external override fun saveState(state: Int)
    external override fun loadState(state: Int)
    external override fun getOptions(): ByteArray
    external override fun setOptions(options: ByteArray)
    external override fun flushLogs()
    external override fun updateAccelerometer(x: Float, y: Float)
    external override fun updateCamera(
        array: ByteBuffer,
        width: Int,
        height: Int,
        rotation: Int,
        rowStride: Int
    )
    external override fun initialiseTileset(width: Int, height: Int, data: ByteArray)
    external override fun destroyTileset()
    external override fun setCameraImage(data: ByteArray)
    external override fun hasRumble(): Boolean
    external override fun hasAccelerometer(): Boolean
    external override fun isCamera(): Boolean
    external override fun printerConnected(): Boolean
    external override fun shouldStartPrinting(): Boolean
    external override fun isPrinting(): Boolean
    external override fun updatePrinter(): Boolean
    external override fun getPrinterStrip(): ByteArray
    external override fun resetPrinter()
    external override fun initWindow()
    external override fun updateWindow()
    external override fun resizeWindow(width: Int, height: Int)
    external override fun destroyWindow()

    private external fun checkVibrationFun(): Boolean
    private external fun checkErrorFun(): Boolean
    private external fun checkTurboFun(): Boolean

    companion object {
        init {
            System.loadLibrary("gbcc")
        }
    }
}
