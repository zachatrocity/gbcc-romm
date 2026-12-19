package com.philj56.gbcc.romm

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.philj56.gbcc.BaseActivity
import com.philj56.gbcc.GLActivity
import com.philj56.gbcc.R
import com.philj56.gbcc.databinding.ActivityRommBrowserBinding
import java.io.File
import java.util.concurrent.Executors

class RommBrowserActivity : BaseActivity() {

    private lateinit var binding: ActivityRommBrowserBinding
    private lateinit var baseDir: File
    private lateinit var mappingStore: RommMappingStore
    private lateinit var adapter: RommGameAdapter

    private val networkExecutor = Executors.newSingleThreadExecutor()
    private val downloadExecutor = Executors.newFixedThreadPool(2)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var platforms: List<RommPlatform> = emptyList()
    private var gbPlatformIds: List<Int> = emptyList()
    private var selectedPlatformIds: List<Int> = emptyList()
    private var currentQuery: String = ""
    private var currentOffset: Int = 0
    private var totalResults: Int = 0
    private val pageSize = 50
    private var searchRequestSeq: Int = 0
    private var pendingSearchRunnable: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRommBrowserBinding.inflate(layoutInflater)
        setContentView(binding.root)

        baseDir = getExternalFilesDir(null) ?: filesDir
        mappingStore = RommMappingStore(this)

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.rommSettingsItem -> {
                    startActivity(Intent(this, RommSettingsActivity::class.java))
                    true
                }
                R.id.rommSyncAllItem -> {
                    syncAllSaves()
                    true
                }
                else -> false
            }
        }

        adapter = RommGameAdapter(
            isDownloaded = { rom -> findLocalRomFile(rom) },
            loadCover = { coverUrl ->
                val cfg = RommPrefs.load(this)
                if (cfg.isConfigured) RommClient(cfg).fetchCoverBytes(coverUrl) else null
            },
            onActionClick = { rom, localFile ->
                if (localFile != null) {
                    launchRom(localFile)
                } else {
                    downloadRom(rom)
                }
            },
            onItemLongClick = { rom, localFile ->
                showRomOptions(rom, localFile)
            }
        )
        binding.gameList.adapter = adapter

        binding.editSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                triggerSearch(reset = true)
                true
            } else {
                false
            }
        }

        binding.editSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                pendingSearchRunnable?.let { mainHandler.removeCallbacks(it) }
                val r = Runnable { triggerSearch(reset = true) }
                pendingSearchRunnable = r
                mainHandler.postDelayed(r, 350L)
            }
        })

        binding.buttonLoadMore.setOnClickListener {
            triggerSearch(reset = false)
        }

        binding.buttonEmptyAction.setOnClickListener {
            if (!RommPrefs.isConfigured(this)) {
                startActivity(Intent(this, RommSettingsActivity::class.java))
            } else {
                loadPlatformsAndInitialRoms()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!RommPrefs.isConfigured(this)) {
            showEmpty(
                getString(R.string.romm_not_configured_prompt),
                getString(R.string.romm_configure_server)
            )
            return
        }
        if (platforms.isEmpty()) {
            loadPlatformsAndInitialRoms()
        } else {
            adapter.notifyDataSetChanged()
        }
    }

    override fun onDestroy() {
        pendingSearchRunnable?.let { mainHandler.removeCallbacks(it) }
        adapter.shutdown()
        networkExecutor.shutdownNow()
        downloadExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun loadPlatformsAndInitialRoms() {
        val cfg = RommPrefs.load(this)
        if (!cfg.isConfigured) return

        binding.loadingBar.visibility = View.VISIBLE
        binding.emptyStateLayout.visibility = View.GONE

        networkExecutor.execute {
            try {
                val client = RommClient(cfg)
                val allPlatforms = client.getPlatforms()
                val gbPlatforms = allPlatforms.filter { it.isGameBoyFamily() }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    platforms = allPlatforms
                    gbPlatformIds = gbPlatforms.map { it.id }
                    buildPlatformChips(gbPlatforms)
                    selectedPlatformIds = gbPlatformIds
                    triggerSearch(reset = true)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    binding.loadingBar.visibility = View.GONE
                    showEmpty(
                        getString(R.string.romm_connection_failed, e.message ?: "Error"),
                        getString(R.string.romm_retry)
                    )
                }
            }
        }
    }

    private fun buildPlatformChips(gbPlatforms: List<RommPlatform>) {
        binding.platformChipGroup.removeAllViews()

        fun addChip(label: String, ids: List<Int>, checked: Boolean) {
            val chip = Chip(this).apply {
                text = label
                isCheckable = true
                isChecked = checked
                setOnClickListener {
                    selectedPlatformIds = ids
                    triggerSearch(reset = true)
                }
            }
            binding.platformChipGroup.addView(chip)
        }

        if (gbPlatforms.isNotEmpty()) {
            addChip(getString(R.string.romm_filter_gb_gbc), gbPlatforms.map { it.id }, true)
            for (p in gbPlatforms) {
                addChip("${p.displayName} (${p.romCount})", listOf(p.id), false)
            }
            // GB / GBC / SGB / GBA platforms are supported
        } else {
            addChip(getString(R.string.romm_filter_all), emptyList(), true)
        }
    }

    private fun triggerSearch(reset: Boolean) {
        val cfg = RommPrefs.load(this)
        if (!cfg.isConfigured) return

        val query = binding.editSearch.text?.toString().orEmpty().trim()
        if (reset) {
            currentQuery = query
            currentOffset = 0
            totalResults = 0
        }
        val offset = currentOffset
        val reqId = ++searchRequestSeq

        binding.loadingBar.visibility = View.VISIBLE
        binding.buttonLoadMore.visibility = View.GONE
        binding.emptyStateLayout.visibility = View.GONE

        networkExecutor.execute {
            try {
                val page = RommClient(cfg).searchRoms(
                    query = currentQuery,
                    platformIds = selectedPlatformIds,
                    limit = pageSize,
                    offset = offset
                )
                runOnUiThread {
                    if (isFinishing || isDestroyed || reqId != searchRequestSeq) return@runOnUiThread
                    binding.loadingBar.visibility = View.GONE
                    totalResults = page.total
                    if (reset) {
                        adapter.submitList(page.items)
                    } else {
                        adapter.appendItems(page.items)
                    }
                    currentOffset += page.items.size

                    if (adapter.itemCount == 0) {
                        binding.textResultSummary.visibility = View.GONE
                        showEmpty(
                            getString(R.string.romm_no_games_found),
                            getString(R.string.romm_retry)
                        )
                    } else {
                        binding.emptyStateLayout.visibility = View.GONE
                        binding.textResultSummary.visibility = View.VISIBLE
                        binding.textResultSummary.text = getString(
                            R.string.romm_results_summary,
                            adapter.itemCount,
                            maxOf(totalResults, adapter.itemCount)
                        )
                        binding.buttonLoadMore.visibility =
                            if (currentOffset < totalResults && page.items.isNotEmpty()) View.VISIBLE else View.GONE
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed || reqId != searchRequestSeq) return@runOnUiThread
                    binding.loadingBar.visibility = View.GONE
                    if (reset) {
                        showEmpty(
                            getString(R.string.romm_search_failed, e.message ?: "Error"),
                            getString(R.string.romm_retry)
                        )
                    } else {
                        Toast.makeText(
                            this,
                            getString(R.string.romm_search_failed, e.message ?: "Error"),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    private fun downloadRom(rom: RommRom) {
        val cfg = RommPrefs.load(this)
        if (!cfg.isConfigured) return

        adapter.setDownloadProgress(rom.id, -1)
        downloadExecutor.execute {
            try {
                val client = RommClient(cfg)
                val downloadedFile = client.downloadRom(rom, baseDir) { downloaded, total ->
                    val pct = if (total > 0L) ((downloaded * 100) / total).toInt().coerceIn(0, 100) else -1
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            adapter.setDownloadProgress(rom.id, pct)
                        }
                    }
                }

                val md5 = RommSaveSyncManager.computeHash(downloadedFile, "MD5")
                mappingStore.put(
                    RommMapping(
                        localFileName = downloadedFile.name,
                        romId = rom.id,
                        romName = rom.name,
                        platformSlug = rom.platformSlug,
                        fsName = rom.fsName,
                        romMd5 = md5
                    )
                )

                // If RomM has a save for this game and local doesn't, pull it automatically!
                var savePulled = false
                if (cfg.autoSyncSaves) {
                    val syncMgr = RommSaveSyncManager(this)
                    if (!syncMgr.getLocalSaveInfo(downloadedFile).exists) {
                        val res = syncMgr.downloadSave(downloadedFile)
                        savePulled = res is SaveSyncResult.Downloaded
                    }
                }

                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    adapter.setDownloadProgress(rom.id, null)
                    adapter.refreshRom(rom.id)
                    val msg = if (savePulled) {
                        getString(R.string.romm_download_complete_with_save, rom.name)
                    } else {
                        getString(R.string.romm_download_complete, rom.name)
                    }
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    adapter.setDownloadProgress(rom.id, null)
                    Toast.makeText(
                        this,
                        getString(R.string.romm_download_failed, e.message ?: "Error"),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun showRomOptions(rom: RommRom, localFile: File?) {
        val options = mutableListOf<String>()
        if (localFile != null) {
            options.add(getString(R.string.romm_play))
            options.add(getString(R.string.romm_sync_save_action))
            options.add(getString(R.string.romm_redownload))
        } else {
            options.add(getString(R.string.romm_download))
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(rom.name)
            .setItems(options.toTypedArray()) { _, which ->
                when (options[which]) {
                    getString(R.string.romm_play) -> localFile?.let { launchRom(it) }
                    getString(R.string.romm_sync_save_action) -> localFile?.let {
                        RommSaveSyncDialog.show(this, it)
                    }
                    getString(R.string.romm_download),
                    getString(R.string.romm_redownload) -> downloadRom(rom)
                }
            }
            .show()
    }

    private fun syncAllSaves() {
        val cfg = RommPrefs.load(this)
        if (!cfg.isConfigured) {
            Toast.makeText(this, R.string.romm_not_configured, Toast.LENGTH_SHORT).show()
            return
        }
        binding.loadingBar.visibility = View.VISIBLE
        Toast.makeText(this, R.string.romm_syncing_all_saves, Toast.LENGTH_SHORT).show()

        networkExecutor.execute {
            try {
                val summary = RommSaveSyncManager(this).syncAllLocalRoms(baseDir)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    binding.loadingBar.visibility = View.GONE
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.romm_sync_all_complete_title)
                        .setMessage(
                            getString(
                                R.string.romm_sync_all_complete_body,
                                summary.uploaded,
                                summary.downloaded,
                                summary.upToDate,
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
                    binding.loadingBar.visibility = View.GONE
                    Toast.makeText(
                        this,
                        getString(R.string.romm_save_error, e.message ?: "Error"),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun findLocalRomFile(rom: RommRom): File? {
        mappingStore.getByRomId(rom.id)?.let { mapping ->
            val mapped = findFileInBaseDir(mapping.localFileName)
            if (mapped != null) return mapped
        }
        val direct = findFileInBaseDir(rom.fsName)
        if (direct != null) return direct
        val extensions = if (isGbaRom(rom)) {
            arrayOf("gba", "gbc", "gb")
        } else {
            arrayOf("gbc", "gb", "gba")
        }
        for (ext in extensions) {
            val candidate = findFileInBaseDir("${rom.fsNameNoExt}.$ext")
            if (candidate != null) return candidate
        }
        return null
    }

    private fun isGbaRom(rom: RommRom): Boolean {
        if (rom.fsExtension.trimStart('.').equals("gba", ignoreCase = true) || isGbaFileName(rom.fsName)) {
            return true
        }
        return RommPlatform(
            id = rom.platformId,
            slug = rom.platformSlug,
            fsSlug = rom.platformSlug,
            name = rom.platformDisplayName,
            displayName = rom.platformDisplayName,
            romCount = 0
        ).isGba()
    }

    private fun findFileInBaseDir(fileName: String): File? {
        val top = File(baseDir, fileName)
        if (top.isFile) return top
        return baseDir.walkTopDown().firstOrNull {
            it.isFile && it.name.equals(fileName, ignoreCase = true)
        }
    }

    private fun launchRom(file: File) {
        val intent = Intent(this, GLActivity::class.java).apply {
            putExtra("file", file.toString())
        }
        startActivity(intent)
    }

    private fun showEmpty(message: String, buttonText: String) {
        binding.emptyStateLayout.visibility = View.VISIBLE
        binding.textEmptyMessage.text = message
        binding.buttonEmptyAction.text = buttonText
    }
}
