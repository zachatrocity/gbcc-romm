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

class MgbaCore : EmulatorCore {
    override val system: EmulatorSystem = EmulatorSystem.GBA

    override fun chdir(dirName: String) = nativeChdir(dirName)
    override fun checkRom(file: String): Boolean = nativeCheckRom(file)
    override fun getErrorMessage(): String = nativeGetErrorMessage()
    override fun loadRom(
        file: String,
        sampleRate: Int,
        samplesPerBuffer: Int,
        saveDir: String,
        configFile: String?,
        cheatFile: String?,
        prefs: SharedPreferences
    ): Boolean = nativeLoadRom(file, sampleRate, samplesPerBuffer, saveDir, configFile, prefs)

    override fun quit() = nativeQuit()
    override fun press(button: Int, pressed: Boolean) = nativePress(button, pressed)
    override fun isPressed(button: Int): Boolean = nativeIsPressed(button)
    override fun toggleTurbo(): Boolean = nativeToggleTurbo()
    override fun toggleMenu() {}
    override fun saveState(state: Int) {
        nativeSaveState(state)
    }
    override fun loadState(state: Int) {
        nativeLoadState(state)
    }

    fun saveStateChecked(slot: Int): Boolean = nativeSaveState(slot)
    fun loadStateChecked(slot: Int): Boolean = nativeLoadState(slot)

    override fun getOptions(): ByteArray = nativeGetOptions()
    override fun setOptions(options: ByteArray) = nativeSetOptions(options)
    override fun checkVibration(): Boolean = nativeCheckVibration()
    override fun checkError(): Boolean = nativeCheckError()
    override fun checkTurbo(): Boolean = nativeCheckTurbo()
    override fun flushLogs() {}
    override fun hasRumble(): Boolean = nativeHasRumble()
    override fun hasAccelerometer(): Boolean = false
    override fun isCamera(): Boolean = false
    override fun supportsPrinter(): Boolean = false
    override fun supportsInGlMenu(): Boolean = false
    override fun initWindow() = nativeInitWindow()
    override fun updateWindow() = nativeUpdateWindow()
    override fun resizeWindow(width: Int, height: Int) = nativeResizeWindow(width, height)
    override fun destroyWindow() = nativeDestroyWindow()

    override fun setPaused(paused: Boolean) = nativeSetPaused(paused)
    override fun reset() = nativeReset()
    override fun setShader(name: String) = nativeSetShader(name)
    override fun getShader(): String = nativeGetShader()
    override fun setFrameBlending(enabled: Boolean) = nativeSetFrameBlending(enabled)
    override fun getFrameBlending(): Boolean = nativeGetFrameBlending()
    override fun setShowFps(enabled: Boolean) = nativeSetShowFps(enabled)
    override fun getShowFps(): Boolean = nativeGetShowFps()
    override fun getFps(): Float = nativeGetFps()
    override fun setTurboSpeed(speed: Float) = nativeSetTurboSpeed(speed)
    override fun getTurboSpeed(): Float = nativeGetTurboSpeed()

    private external fun nativeChdir(dirName: String)
    private external fun nativeCheckRom(file: String): Boolean
    private external fun nativeGetErrorMessage(): String
    private external fun nativeLoadRom(
        file: String,
        sampleRate: Int,
        samplesPerBuffer: Int,
        saveDir: String,
        configFile: String?,
        prefs: SharedPreferences
    ): Boolean
    private external fun nativeQuit()
    private external fun nativeSetPaused(paused: Boolean)
    private external fun nativePress(button: Int, pressed: Boolean)
    private external fun nativeIsPressed(button: Int): Boolean
    private external fun nativeToggleTurbo(): Boolean
    private external fun nativeSetTurboSpeed(speed: Float)
    private external fun nativeGetTurboSpeed(): Float
    private external fun nativeSaveState(slot: Int): Boolean
    private external fun nativeLoadState(slot: Int): Boolean
    private external fun nativeReset()
    private external fun nativeSetShader(shaderName: String)
    private external fun nativeGetShader(): String
    private external fun nativeSetFrameBlending(enabled: Boolean)
    private external fun nativeGetFrameBlending(): Boolean
    private external fun nativeSetShowFps(enabled: Boolean)
    private external fun nativeGetShowFps(): Boolean
    private external fun nativeGetFps(): Float
    private external fun nativeGetOptions(): ByteArray
    private external fun nativeSetOptions(options: ByteArray)
    private external fun nativeCheckVibration(): Boolean
    private external fun nativeCheckTurbo(): Boolean
    private external fun nativeCheckError(): Boolean
    private external fun nativeHasRumble(): Boolean
    private external fun nativeInitWindow()
    private external fun nativeUpdateWindow()
    private external fun nativeResizeWindow(width: Int, height: Int)
    private external fun nativeDestroyWindow()

    companion object {
        init {
            System.loadLibrary("gba")
        }
    }
}
