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

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.AdaptiveIconDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.util.TypedValue
import android.view.MenuItem
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.Button
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.view.forEach
import androidx.fragment.app.DialogFragment
import androidx.preference.PreferenceManager
import androidx.transition.TransitionManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.philj56.gbcc.animations.CircularReveal
import com.philj56.gbcc.databinding.ActivityMainBinding
import com.philj56.gbcc.databinding.DialogDirectoryActionsBinding
import com.philj56.gbcc.databinding.DialogRomActionsBinding
import com.philj56.gbcc.main.*
import com.philj56.gbcc.romm.RommBrowserActivity
import com.philj56.gbcc.romm.RommCoverCache
import com.philj56.gbcc.romm.RommGameDetailDialog
import com.philj56.gbcc.romm.RommMapping
import com.philj56.gbcc.romm.RommMappingStore
import com.philj56.gbcc.romm.RommPrefs
import com.philj56.gbcc.romm.RommSaveSyncDialog
import com.philj56.gbcc.romm.RommSaveSyncManager
import com.philj56.gbcc.romm.RommSettingsActivity
import java.util.concurrent.Executors
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private const val BACK_DELAY: Int = 2000
private const val SAVE_DIR: String = "saves"
const val IMPORTED_SAVE_SUBDIR: String = "imported"

class MainActivity : BaseActivity() {

    private enum class SelectionMode {
        NORMAL, MOVE, DELETE, SELECT
    }

    private var selectionMode = SelectionMode.NORMAL
    private val moveSelection = mutableListOf<File>()
    private lateinit var files: ArrayList<File>
    private lateinit var currentDir: File
    private lateinit var baseDir: File
    private lateinit var binding: ActivityMainBinding
    private lateinit var mappingStore: RommMappingStore
    private lateinit var coverCache: RommCoverCache
    private val metadataExecutor = Executors.newSingleThreadExecutor()
    private var localSearchQuery: String = ""
    private var hydratedMappingsOnce: Boolean = false

    private var timeBackPressed: Long = 0

    private val fileAdapter = FileAdapter(
        onClick = { file, view -> onListItemClick(file, view) },
        onLongClick = { file, view -> onListItemLongClick(file, view) },
        onInfoClick = { file, mapping -> showLocalRomDetails(file, mapping) }
    )
    private val pathAdapter = PathAdapter(
        onClick = { file -> onPathItemClick(file) }
    )

    private val toolbarTransition = CircularReveal()
        .setDuration(300)
        .setInterpolator(AccelerateDecelerateInterpolator())


    override fun onCreate(savedInstanceState: Bundle?) {
        PreferenceManager.setDefaultValues(this, R.xml.preferences, true)
        PreferenceManager.setDefaultValues(this, R.xml.preferences_audio, true)
        PreferenceManager.setDefaultValues(this, R.xml.preferences_behaviour, true)
        PreferenceManager.setDefaultValues(this, R.xml.preferences_display, true)
        PreferenceManager.setDefaultValues(this, R.xml.preferences_graphics, true)
        PreferenceManager.setDefaultValues(this, R.xml.preferences_miscellaneous, true)
        AppCompatDelegate.setDefaultNightMode(
            when (PreferenceManager.getDefaultSharedPreferences(this)
                .getString("night_mode", null)) {
                "on" -> AppCompatDelegate.MODE_NIGHT_YES
                "off" -> AppCompatDelegate.MODE_NIGHT_NO
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback { backPress() }
        baseDir = getExternalFilesDir(null) ?: filesDir
        currentDir = baseDir
        mappingStore = RommMappingStore(this)
        coverCache = RommCoverCache(this)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.editLocalSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                localSearchQuery = s?.toString().orEmpty().trim()
                updateFiles()
            }
        })

        // Set up the toolbars
        binding.mainToolbar.setOnMenuItemClickListener { item -> onMenuItemClick(item) }
        binding.fileToolbar.setOnMenuItemClickListener { item -> onMenuItemClick(item) }
        binding.fileToolbar.setNavigationOnClickListener { clearSelection() }
        binding.moveToolbar.setOnMenuItemClickListener { item -> onMenuItemClick(item) }
        binding.moveToolbar.setNavigationOnClickListener { clearSelection() }

        toolbarTransition.addTarget(binding.mainAppBarLayout)
        toolbarTransition.addTarget(binding.fileAppBarLayout)
        toolbarTransition.addTarget(binding.moveAppBarLayout)

        binding.fileList.adapter = fileAdapter
        binding.fileList.itemAnimator = null
        binding.path.adapter = pathAdapter
        binding.path.itemAnimator = null
        changeDir(baseDir)
        updateFiles()

        // Check if the version has changed since last launch, and perform some setup if so
        Thread {
            val lastLaunchVersion = filesDir.resolve("lastLaunchVersion")
            val versionChanged = !lastLaunchVersion.exists()
                || !lastLaunchVersion.readText().startsWith("${BuildConfig.VERSION_CODE}")
            if (versionChanged) {
                lastLaunchVersion.createNewFile()
                lastLaunchVersion.writeText("${BuildConfig.VERSION_CODE}\n")

                baseDir.resolve("Tutorial.gbc").outputStream().use {
                    assets.open("Tutorial.gbc").copyTo(it)
                }
            }
            val shadersDir = File("$filesDir/shaders")
            shadersDir.mkdirs()
            assets.list("shaders")?.forEach { shader ->
                val file = File(shadersDir, shader)
                if (versionChanged || !file.exists()) {
                    assets.open("shaders/$shader").use { iStream ->
                        FileOutputStream(file).use { iStream.copyTo(it) }
                    }
                }
            }
            if (versionChanged) {
                runOnUiThread { updateFiles() }
            }
        }.start()
    }

    override fun onPause() {
        supportFragmentManager.fragments.forEach {
            if (it is DialogFragment) {
                it.dismissAllowingStateLoss()
            }
        }
        clearSelection()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        delegate.applyDayNight()
        updateFiles()
        hydrateExistingMappingsIfNeeded()
    }

    override fun onDestroy() {
        fileAdapter.shutdown()
        metadataExecutor.shutdownNow()
        super.onDestroy()
    }

    override fun onContentChanged() {
        super.onContentChanged()
        updateFiles()
    }

    private fun beginSelection() {
        TransitionManager.beginDelayedTransition(binding.mainLayout, toolbarTransition)
        binding.fileAppBarLayout.visibility = View.VISIBLE
        binding.mainAppBarLayout.visibility = View.INVISIBLE
        fileAdapter.notifyDataSetChanged()
    }

    private fun clearSelection() {
        selectionMode = SelectionMode.NORMAL
        val hadSelection = fileAdapter.selected.isNotEmpty()
        if (hadSelection) {
            fileAdapter.selected.clear()
            binding.fileList.forEach { view ->
                view.isActivated = false
                view.invalidateDrawable(view.background)
            }
        }
        moveSelection.clear()
        binding.mainAppBarLayout.visibility = View.VISIBLE
        binding.fileAppBarLayout.visibility = View.INVISIBLE
        binding.moveAppBarLayout.visibility = View.INVISIBLE
        if (hadSelection) {
            fileAdapter.notifyDataSetChanged()
        }
    }

    private fun updateFiles() {
        val mappings = mappingStore.allByLowerFileName()
        fileAdapter.updateMetadata(mappings, coverCache)

        val query = localSearchQuery
        val unsorted = currentDir.listFiles { file ->
            file.name.matches(Regex(".*\\.(gbc?|gba)", RegexOption.IGNORE_CASE)) or file.isDirectory
        }
        val filtered = unsorted?.filter { file ->
            if (query.isBlank()) {
                true
            } else if (file.isDirectory) {
                file.name.contains(query, ignoreCase = true)
            } else {
                val mapping = mappings[file.name.lowercase()]
                file.nameWithoutExtension.contains(query, ignoreCase = true) ||
                    (mapping?.matchesLocalSearch(query) == true)
            }
        }
        files = filtered?.sortedWith(
            compareBy(
                { !it.isDirectory },
                { file ->
                    if (file.isDirectory) file.name.lowercase()
                    else (mappings[file.name.lowercase()]?.romName?.ifBlank { null } ?: file.nameWithoutExtension).lowercase()
                }
            )
        )?.toCollection(ArrayList()) ?: ArrayList()
        fileAdapter.submitList(files)
    }

    private fun hydrateExistingMappingsIfNeeded() {
        if (hydratedMappingsOnce || !RommPrefs.isConfigured(this)) return
        val unhydrated = mappingStore.all().filter { m ->
            val needsMetadata = m.metadata == null || m.metadataUpdatedAtMs == 0L
            val hasCoverFile = m.coverFileName != null && coverCache.getCoverFile(m.coverFileName) != null
            val needsCover = !hasCoverFile && m.metadata?.coverCandidates()?.isNotEmpty() == true
            needsMetadata || needsCover
        }
        if (unhydrated.isEmpty()) {
            hydratedMappingsOnce = true
            return
        }
        hydratedMappingsOnce = true
        metadataExecutor.execute {
            val syncMgr = RommSaveSyncManager(this)
            var changed = false
            for (mapping in unhydrated) {
                val candidate = findLocalRomFileByName(mapping.localFileName) ?: continue
                try {
                    val updated = syncMgr.syncMetadataForLocalRom(candidate, forceRefresh = false)
                    if (updated?.metadata != null || updated?.coverFileName != null) changed = true
                } catch (_: Exception) {
                }
            }
            if (changed) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) updateFiles()
                }
            }
        }
    }

    private fun findLocalRomFileByName(fileName: String): File? {
        val direct = File(baseDir, fileName)
        if (direct.exists() && direct.isFile) return direct
        return baseDir.walkTopDown().firstOrNull { it.isFile && it.name.equals(fileName, ignoreCase = true) }
    }

    private fun showLocalRomDetails(file: File, mapping: RommMapping?, onDismiss: (() -> Unit)? = null) {
        RommGameDetailDialog.showForLocalRom(
            activity = this,
            romFile = file,
            mapping = mapping,
            onPlay = { switchToGL(file.toString()) },
            onRefreshMetadata = { refreshMetadataForSingleRom(file) },
            onSyncSave = { RommSaveSyncDialog.show(this, file) },
            onDismiss = onDismiss
        )
    }

    private fun refreshMetadataForSingleRom(file: File) {
        if (!RommPrefs.isConfigured(this)) {
            Toast.makeText(this, R.string.romm_not_configured, Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, R.string.romm_fetching_metadata, Toast.LENGTH_SHORT).show()
        metadataExecutor.execute {
            try {
                val updated = RommSaveSyncManager(this).syncMetadataForLocalRom(file, forceRefresh = true)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    updateFiles()
                    if (updated != null) {
                        Toast.makeText(
                            this,
                            getString(R.string.romm_metadata_updated, updated.romName),
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        Toast.makeText(
                            this,
                            getString(R.string.romm_metadata_not_found, file.nameWithoutExtension),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    Toast.makeText(
                        this,
                        getString(R.string.romm_metadata_error, e.message ?: "Error"),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun refreshMetadataForAllRoms() {
        if (!RommPrefs.isConfigured(this)) {
            Toast.makeText(this, R.string.romm_not_configured, Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, R.string.romm_fetching_metadata, Toast.LENGTH_SHORT).show()
        metadataExecutor.execute {
            try {
                val summary = RommSaveSyncManager(this).syncAllLocalMetadata(baseDir, forceRefresh = true)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    updateFiles()
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.romm_metadata_sync_complete_title)
                        .setMessage(
                            getString(
                                R.string.romm_metadata_sync_complete_body,
                                summary.updated,
                                summary.alreadyFresh,
                                summary.unmatched,
                                summary.failed
                            )
                        )
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    Toast.makeText(
                        this,
                        getString(R.string.romm_metadata_error, e.message ?: "Error"),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun toggleSelection(file: File) {
        if (file in fileAdapter.selected) {
            fileAdapter.selected.remove(file)
            if (fileAdapter.selected.isEmpty()) {
                TransitionManager.beginDelayedTransition(
                    binding.mainLayout,
                    toolbarTransition
                )
                clearSelection()
            }
        } else {
            fileAdapter.selected.add(file)
        }
    }

    private fun onPathItemClick(dir: File) {
        changeDir(baseDir.resolve(dir))
    }

    private fun onListItemClick(file: File, view: View) {
        when (selectionMode) {
            SelectionMode.DELETE -> {
            }
            SelectionMode.MOVE -> {
                if (file.isDirectory) {
                    currentDir = file
                    updateFiles()
                }
            }
            SelectionMode.NORMAL -> {
                if (file.isDirectory) {
                    changeDir(file)
                } else {
                    switchToGL(file.toString())
                }
            }
            SelectionMode.SELECT -> {
                if (file.isDirectory) {
                    changeDir(file)
                } else {
                    toggleSelection(file)
                    view.isActivated = file in fileAdapter.selected
                    view.invalidateDrawable(view.background)
                }
            }
        }
    }

    private fun onListItemLongClick(file: File, view: View) {
        when (selectionMode) {
            SelectionMode.SELECT -> {
               if (file.isDirectory) {
                   toggleSelection(file)
                   view.isActivated = file in fileAdapter.selected
                   view.invalidateDrawable(view.background)
               }
            }
            else -> {
                if (fileAdapter.selected.isEmpty()) {
                    selectionMode = SelectionMode.SELECT
                    fileAdapter.selected.add(file)
                    view.isActivated = true
                    view.invalidateDrawable(view.background)

                    if (file.isDirectory) {
                        showDirectoryActionsDialog(file)
                    } else {
                        showRomActionsDialog(file)
                    }
                }
            }
        }
    }

    private fun onMenuItemClick(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.searchItem -> {
                val showing = binding.localSearchLayout.visibility == View.VISIBLE
                if (showing) {
                    binding.editLocalSearch.text?.clear()
                    binding.localSearchLayout.visibility = View.GONE
                } else {
                    binding.localSearchLayout.visibility = View.VISIBLE
                    binding.editLocalSearch.requestFocus()
                }
            }
            R.id.rommItem -> {
                val target = if (RommPrefs.isConfigured(this)) {
                    RommBrowserActivity::class.java
                } else {
                    RommSettingsActivity::class.java
                }
                startActivity(Intent(this, target))
            }
            R.id.refreshMetadataItem -> refreshMetadataForAllRoms()
            R.id.importItem -> selectImportFiles()
            R.id.settingsItem -> startActivity(Intent(this, SettingsActivity::class.java))
            R.id.folderItem -> {
                val dialog = EditTextDialogFragment(R.string.create_folder, "") { name ->
                    createFolder(name)
                }
                dialog.show(supportFragmentManager, "")
            }
            R.id.exportItem -> selectExportDir()
            R.id.deleteItem -> {
                selectionMode = SelectionMode.DELETE
                val count = fileAdapter.selected.count()
                MaterialAlertDialogBuilder(this)
                    .setMessage(resources.getQuantityString(R.plurals.delete_confirmation, count, count))
                    .setPositiveButton(R.string.delete) { _, _ -> performDelete() }
                    .setNegativeButton(android.R.string.cancel) { _, _ -> clearSelection() }
                    .setOnCancelListener { clearSelection() }
                    .show()
            }
            R.id.moveItem -> {
                selectionMode = SelectionMode.MOVE
                moveSelection.addAll(0, fileAdapter.selected)
                binding.moveAppBarLayout.visibility = View.VISIBLE
                binding.fileAppBarLayout.visibility = View.INVISIBLE
                binding.mainAppBarLayout.visibility = View.INVISIBLE
            }
            R.id.confirmMoveItem -> {
                Thread {
                    moveSelection.forEach { file ->
                        val newFile = File(currentDir, file.name)
                        file.renameTo(newFile)
                    }
                    runOnUiThread {
                        clearSelection()
                        updateFiles()
                    }
                }.start()
            }
        }
        return true
    }

    private fun switchToGL(filename: String) {
        val intent = Intent(this, GLActivity::class.java).apply {
            putExtra("file", filename)
        }
        startActivity(intent)
    }

    private fun changeDir(dir: File) {
        currentDir = dir
        val pathList = if (currentDir == baseDir) {
            listOf(File(""))
        } else {
            currentDir
                .relativeTo(baseDir)
                .path
                .split(File.separatorChar)
                .runningFold(File("")) { a, b -> a.resolve(b) }
        }
        pathAdapter.submitList(pathList) {
            val count = pathAdapter.itemCount - 1
            for (index in 0..count) {
                val viewHolder = binding.path.findViewHolderForAdapterPosition(index)
                viewHolder?.itemView?.findViewById<Button>(R.id.pathButton)?.isActivated = (index == count)
            }
        }
        updateFiles()
    }

    private fun createFolder(name: String) {
        if (currentDir.resolve(name).mkdirs()) {
            updateFiles()
        } else {
            Toast.makeText(
                baseContext,
                getString(R.string.message_failed_create_folder, name),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun performDelete() {
        fileAdapter.selected.forEach { file ->
            val index = files.indexOf(file)
            if (index >= 0) {
                files.removeAt(index)
                fileAdapter.notifyItemRemoved(index)
            }
            if (!file.isDirectory) {
                val existing = mappingStore.getByLocalFile(file.name)
                mappingStore.removeByLocalFile(file.name)
                if (existing?.coverFileName != null &&
                    mappingStore.all().none { it.coverFileName == existing.coverFileName }
                ) {
                    coverCache.deleteCover(existing.coverFileName)
                }
            }
            file.deleteRecursively()
        }
        clearSelection()
    }

    private fun showDirectoryActionsDialog(file: File) {
        val binding = DialogDirectoryActionsBinding.inflate(layoutInflater)
        val dialog = MaterialAlertDialogBuilder(this)
            .setView(binding.root)
            .setOnCancelListener { clearSelection() }
            .show()

        binding.buttonSelectItems.setOnClickListener {
            beginSelection()
            dialog.dismiss()
        }
        binding.buttonRenameDirectory.setOnClickListener {
            showRenameDialog(file)
            dialog.dismiss()
        }
    }

    private fun showRomActionsDialog(file: File) {
        val binding = DialogRomActionsBinding.inflate(layoutInflater)
        if (file.extension.equals("gba", ignoreCase = true)) {
            binding.buttonEditCheats.visibility = View.GONE
            binding.buttonMultiplayer.visibility = View.GONE
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setView(binding.root)
            .setOnCancelListener { clearSelection() }
            .show()

        binding.buttonGameDetails.setOnClickListener {
            dialog.dismiss()
            showLocalRomDetails(file, mappingStore.getByLocalFile(file.name)) {
                clearSelection()
            }
        }
        binding.buttonMultiplayer.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setView(R.layout.dialog_multiplayer_searching)
                .setOnDismissListener { clearSelection() }
                .show()
            dialog.dismiss()
        }
        binding.buttonSelectItems.setOnClickListener {
            beginSelection()
            dialog.dismiss()
        }
        binding.buttonRenameRom.setOnClickListener {
            showRenameDialog(file)
            dialog.dismiss()
        }
        binding.buttonRommSyncSave.setOnClickListener {
            dialog.dismiss()
            RommSaveSyncDialog.show(this, file) { clearSelection() }
        }
        binding.buttonDeleteSave.setOnClickListener {
            showSaveDeleteDialog()
            dialog.dismiss()
        }
        binding.buttonEditCheats.setOnClickListener {
            val intent = Intent(this, CheatActivity::class.java).apply {
                putExtra("file", file.name)
            }
            startActivity(intent)
            dialog.dismiss()
        }
        binding.buttonEditConfig.setOnClickListener {
            val intent = Intent(this, RomConfigActivity::class.java).apply {
                putExtra("file", file.name)
            }
            startActivity(intent)
            dialog.dismiss()
        }
        binding.buttonAddShortcut.setOnClickListener {
            if (!ShortcutManagerCompat.isRequestPinShortcutSupported(this)) {
                return@setOnClickListener
            }
            val iconResource = when (file.extension.lowercase()) {
                "gba" -> R.drawable.ic_game_shortcut_gba
                "gbc" -> R.drawable.ic_game_shortcut_gbc
                else -> R.drawable.ic_game_shortcut_dmg
            }
            val icon =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val iconSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 108f, resources.displayMetrics).toInt()
                    val borderSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 18f, resources.displayMetrics).toInt()

                    val drawable = AdaptiveIconDrawable(
                        IconCompat.createWithResource(this, R.drawable.ic_launcher_background).loadDrawable(this),
                        IconCompat.createWithResource(this, iconResource).loadDrawable(this),
                    )
                    drawable.setBounds(borderSize, borderSize, iconSize - borderSize, iconSize - borderSize)

                    val bitmap = Bitmap.createBitmap(iconSize, iconSize, Bitmap.Config.ARGB_8888)
                    drawable.draw(Canvas(bitmap))
                    IconCompat.createWithAdaptiveBitmap(bitmap)
                } else {
                    IconCompat.createWithResource(this, iconResource)
                }
            val label = mappingStore.getByLocalFile(file.name)?.romName?.ifBlank { null } ?: file.nameWithoutExtension
            val shortcut = ShortcutInfoCompat.Builder(this, "launch_${file.name}")
                .setShortLabel(label)
                .setLongLabel("Open $label")
                .setIcon(icon)
                .setIntents(
                    arrayOf(
                        /* Clear any existing activities, and launch the game */
                        Intent(this, MainActivity::class.java).apply {
                            action = Intent.ACTION_VIEW
                            flags = Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK
                        },
                        Intent(this, GLActivity::class.java).apply {
                            action = resources.getString(R.string.launch_game_intent)
                            putExtra("file", file.toString())
                        }
                    )
                )
                .build()

            ShortcutManagerCompat.requestPinShortcut(this, shortcut, null)
        }
    }

    private fun showRenameDialog(file: File) {
        selectionMode = SelectionMode.NORMAL
        val dialog = EditTextDialogFragment(R.string.rename_rom, file.nameWithoutExtension) { name ->
            if (file.isDirectory) {
                file.renameTo(File("${file.parent}/$name"))
                updateFiles()
                return@EditTextDialogFragment
            }
            val configFile = filesDir.resolve("config/${file.nameWithoutExtension}.cfg")
            val cheatFile = filesDir.resolve("config/${file.nameWithoutExtension}.cheats")
            val savFile = filesDir.resolve("saves/${file.nameWithoutExtension}.sav")
            if (configFile.exists()) {
                configFile.renameTo(filesDir.resolve("config/$name.cfg"))
            }
            if (cheatFile.exists()) {
                cheatFile.renameTo(filesDir.resolve("config/$name.cheats"))
            }
            if (savFile.exists()) {
                savFile.renameTo(filesDir.resolve("saves/$name.sav"))
            }
            for (n in 0..10) {
                val state = filesDir.resolve("saves/${file.nameWithoutExtension}.s$n")
                if (state.exists()) {
                    state.renameTo(filesDir.resolve("saves/$name.s$n"))
                }
            }
            val newName = "$name.${file.extension}"
            if (file.renameTo(File("${file.parent}/$newName"))) {
                RommMappingStore(this).renameLocalFile(file.name, newName)
            }
            updateFiles()
        }
        dialog.setOnDismissListener { clearSelection() }
        dialog.show(supportFragmentManager, "")
    }

    private fun showSaveDeleteDialog() {
        selectionMode = SelectionMode.DELETE
        val count = fileAdapter.selected.count()
        MaterialAlertDialogBuilder(this)
            .setMessage(resources.getQuantityString(R.plurals.delete_save_confirmation, count, count))
            .setPositiveButton(R.string.delete) { _, _ -> performSaveDelete() }
            .setNegativeButton(android.R.string.cancel) { _, _ -> clearSelection() }
            .setOnCancelListener { clearSelection() }
            .show()
    }

    private fun performSaveDelete() {
        val saveDir = filesDir.resolve(SAVE_DIR)
        fileAdapter.selected.forEach { file ->
            saveDir.listFiles { _, name ->
                name.startsWith(file.nameWithoutExtension)
            }?.forEach { save ->
                save.delete()
            }
        }
        clearSelection()
    }

    private fun selectImportFiles() {
        try {
            performImport.launch("*/*")
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(
                baseContext,
                getString(R.string.message_no_files_app),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun selectExportDir() {
        val saveDir = filesDir.resolve(SAVE_DIR)
        if (!saveDir.isDirectory || (saveDir.list()?.none { it.endsWith(".sav") } == true)) {
            Toast.makeText(baseContext, getString(R.string.message_no_export), Toast.LENGTH_SHORT)
                .show()
            return
        }
        try {
            performExport.launch("application/zip")
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(
                baseContext,
                getString(R.string.message_no_files_app),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun getFileName(uri: Uri): String? {
        return contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) {
                return@use null
            }

            val name = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val ret = cursor.getString(name)

            while (cursor.moveToNext()) {
                Log.i("GBCC", cursor.getString(name))
            }

            return ret
        }
    }

    private fun importFile(uri: Uri) {
        fun doCopy(input: InputStream, name: String) {
            val dir = if (name.endsWith("sav", ignoreCase = true)) {
                filesDir.resolve(SAVE_DIR).resolve(IMPORTED_SAVE_SUBDIR)
            } else {
                currentDir
            }
            val file = dir.resolve(name)
            file.parentFile?.mkdirs()
            file.outputStream().use { output ->
                input.copyTo(output)
            }
        }

        fun importZipWithCharset(iStream: InputStream, charset: Charset) : Exception? {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    ZipInputStream(iStream, charset)
                } else {
                    ZipInputStream(iStream)
                }.use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null) {
                        if (entry.name.matches(Regex(".*\\.(gbc?|gba|sav|s[0-9])", RegexOption.IGNORE_CASE))) {
                            doCopy(zip, entry.name)
                        }
                        entry = zip.nextEntry
                    }
                }
            } catch (e: IllegalArgumentException) {
                return e
            } catch (e: ZipException) {
                return e
            } catch (e: IOException) {
                return e
            }
            return null
        }

        fun showImportFailToast() {
            runOnUiThread {
                Toast.makeText(
                    baseContext,
                    getString(R.string.message_failed_import, uri),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        val name = getFileName(uri)
        when {
            name == null -> {
                runOnUiThread {
                    Toast.makeText(
                        baseContext,
                        getString(R.string.message_failed_name),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            name.matches(Regex(".*\\.(gbc?|gba|sav|s[0-9])", RegexOption.IGNORE_CASE)) -> {
                val iStream =
                    try {
                        contentResolver.openInputStream(uri)
                    } catch (e: FileNotFoundException) {
                        null
                    }
                if (iStream == null) {
                    showImportFailToast()
                    return
                }
                doCopy(iStream, name)
                iStream.close()
            }
            contentResolver.getType(uri).equals("application/zip")
                    or contentResolver.getType(uri).equals("application/x-zip-compressed")
                    or name.endsWith("zip") -> {
                val iStream =
                    try {
                        contentResolver.openInputStream(uri)
                    } catch (e: FileNotFoundException) {
                        null
                    }
                if (iStream == null) {
                    showImportFailToast()
                    return
                }
                // We have no way of knowing what encoding was used to create the zip,
                // so just try utf-8, then cp437, then give up
                var e = importZipWithCharset(iStream, StandardCharsets.UTF_8)
                if (e != null) {
                    // importZipWithCharset closes the input stream, so we have to open a new one
                    val iStream2 =
                        try {
                            contentResolver.openInputStream(uri)
                        } catch (e: FileNotFoundException) {
                            null
                        }
                    if (iStream2 == null) {
                        showImportFailToast()
                        return
                    }
                    e = importZipWithCharset(iStream2, Charset.forName("Cp437"))
                    if (e != null) {
                        runOnUiThread {
                            MaterialAlertDialogBuilder(this).run {
                                setTitle(
                                    resources.getString(
                                        R.string.error_zip_title,
                                        e.message
                                    )
                                )
                                setMessage(R.string.error_zip_body)
                                setPositiveButton(android.R.string.ok, null)
                                show()
                            }
                        }
                    }
                }
            }
            else -> {
                runOnUiThread {
                    Toast.makeText(
                        baseContext,
                        getString(R.string.message_failed_import, name),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private val performImport = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { resultData: List<Uri>? ->
        if (resultData == null) {
            return@registerForActivityResult
        }
        // Run the import in the background to avoid blocking the UI
        Thread {
            if (resultData.size >= 10) {
                // Give the user some notification that an import is occurring
                runOnUiThread {
                    Toast.makeText(
                        baseContext,
                        resources.getQuantityString(
                            R.plurals.message_importing,
                            resultData.size,
                            resultData.size
                        ),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            resultData.forEach { importFile(it) }

            // updateFiles needs to be run on the main thread, however
            runOnUiThread { updateFiles() }

            // Go through the imported saves and prompt to overwrite if they already exist
            val existing = ArrayList<File>()
            val saveDir = filesDir.resolve(SAVE_DIR)
            val importDir = saveDir.resolve(IMPORTED_SAVE_SUBDIR)
            for (file in importDir.walk()) {
                if (file == importDir) {
                    continue
                }
                val dest = saveDir.resolve(file.name)
                if (dest.exists()) {
                    existing.add(file)
                } else {
                    file.renameTo(dest)
                }
            }
            if (existing.size > 0) {
                existing.sort()
                val dialog = ImportOverwriteDialogFragment(existing)
                dialog.show(supportFragmentManager, "")
            } else {
                importDir.delete()
            }
        }.start()
    }

    private val performExport = registerForActivityResult(CreateSaveExportZip()) { uri: Uri? ->
        if (uri == null) {
            return@registerForActivityResult
        }
        Thread {
            val saveDir = filesDir.resolve(SAVE_DIR)
            val saves = saveDir.listFiles { path -> path.extension == "sav" }
                ?: return@Thread
            contentResolver.openOutputStream(uri).use { outputStream ->
                ZipOutputStream(outputStream).use { zip ->
                    saves.forEach { file ->
                        zip.putNextEntry(ZipEntry(file.name))
                        file.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            }
            runOnUiThread {
                Toast.makeText(
                    baseContext,
                    resources.getQuantityString(
                        R.plurals.message_export_complete,
                        saves.size,
                        saves.size
                    ),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }.start()
    }

    private fun backPress() {
        if (binding.localSearchLayout.visibility == View.VISIBLE) {
            binding.editLocalSearch.text?.clear()
            binding.localSearchLayout.visibility = View.GONE
            return
        }

        if (currentDir != baseDir) {
            changeDir(currentDir.parentFile ?: baseDir)
            return
        }

        if (timeBackPressed + BACK_DELAY > System.currentTimeMillis()) {
            finish()
            return
        }

        timeBackPressed = System.currentTimeMillis()

        Toast.makeText(baseContext, getString(R.string.message_repeat_back), Toast.LENGTH_SHORT)
            .show()
    }
}
