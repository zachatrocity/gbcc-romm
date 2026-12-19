package com.philj56.gbcc.romm

import android.app.Activity
import android.graphics.BitmapFactory
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.philj56.gbcc.R
import com.philj56.gbcc.databinding.DialogRommGameDetailBinding
import java.io.File
import java.util.concurrent.Executors

object RommGameDetailDialog {
    private val loader = Executors.newCachedThreadPool()

    fun showForRommGame(
        activity: Activity,
        rom: RommRom,
        localFile: File?,
        onPlay: (() -> Unit)? = null,
        onDownload: (() -> Unit)? = null,
        onSyncSave: (() -> Unit)? = null
    ) {
        val binding = DialogRommGameDetailBinding.inflate(LayoutInflater.from(activity))
        val platformLabel = rom.platformDisplayName.ifBlank { rom.platformSlug.uppercase() }
        val fileInfoParts = mutableListOf<String>()
        if (rom.fsName.isNotBlank()) fileInfoParts.add(rom.fsName)
        if (rom.fsSizeBytes > 0L) fileInfoParts.add(RommGameAdapter.formatSize(rom.fsSizeBytes))
        if (localFile != null) fileInfoParts.add(activity.getString(R.string.romm_downloaded_badge))

        bindMetadataViews(
            activity = activity,
            binding = binding,
            title = rom.name,
            platformLabel = platformLabel,
            fileInfo = fileInfoParts.joinToString(" • "),
            fallbackIcon = fallbackIconFor(rom.platformSlug, rom.fsName),
            metadata = rom.metadata,
            cachedCoverFileName = null,
            remoteCoverUrls = rom.coverCandidates(preferLarge = true)
        )

        val builder = MaterialAlertDialogBuilder(activity)
            .setView(binding.root)
            .setNegativeButton(android.R.string.cancel, null)

        if (localFile != null) {
            if (onPlay != null) {
                builder.setPositiveButton(R.string.romm_play) { _, _ -> onPlay() }
            }
            if (onSyncSave != null) {
                builder.setNeutralButton(R.string.romm_sync_save_action) { _, _ -> onSyncSave() }
            }
        } else if (onDownload != null) {
            builder.setPositiveButton(R.string.romm_download) { _, _ -> onDownload() }
        }

        builder.show()
    }

    fun showForLocalRom(
        activity: Activity,
        romFile: File,
        mapping: RommMapping?,
        onPlay: () -> Unit,
        onRefreshMetadata: (() -> Unit)? = null,
        onSyncSave: (() -> Unit)? = null,
        onDismiss: (() -> Unit)? = null
    ) {
        val binding = DialogRommGameDetailBinding.inflate(LayoutInflater.from(activity))
        val title = mapping?.romName?.ifBlank { null } ?: romFile.nameWithoutExtension
        val platformLabel = mapping?.platformDisplayName?.ifBlank { null }
            ?: mapping?.platformSlug?.ifBlank { null }?.uppercase()
            ?: romFile.extension.uppercase()
        val fileInfo = buildString {
            append(romFile.name)
            val size = romFile.length()
            if (size > 0L) {
                append(" • ")
                append(RommGameAdapter.formatSize(size))
            }
        }

        bindMetadataViews(
            activity = activity,
            binding = binding,
            title = title,
            platformLabel = platformLabel,
            fileInfo = fileInfo,
            fallbackIcon = fallbackIconFor(mapping?.platformSlug.orEmpty(), romFile.name),
            metadata = mapping?.metadata,
            cachedCoverFileName = mapping?.coverFileName,
            remoteCoverUrls = mapping?.metadata?.coverCandidates(preferLarge = true).orEmpty()
        )

        val builder = MaterialAlertDialogBuilder(activity)
            .setView(binding.root)
            .setPositiveButton(R.string.romm_play) { _, _ -> onPlay() }
            .setNegativeButton(android.R.string.ok, null)
            .setOnDismissListener { onDismiss?.invoke() }

        if (onRefreshMetadata != null && RommPrefs.isConfigured(activity)) {
            val labelRes = if (mapping?.metadata != null) {
                R.string.romm_refresh_metadata
            } else {
                R.string.romm_fetch_metadata
            }
            builder.setNeutralButton(labelRes) { _, _ -> onRefreshMetadata() }
        } else if (onSyncSave != null && RommPrefs.isConfigured(activity)) {
            builder.setNeutralButton(R.string.romm_sync_save_action) { _, _ -> onSyncSave() }
        }

        builder.show()
    }

    private fun bindMetadataViews(
        activity: Activity,
        binding: DialogRommGameDetailBinding,
        title: String,
        platformLabel: String,
        fileInfo: String,
        fallbackIcon: Int,
        metadata: RommMetadata?,
        cachedCoverFileName: String?,
        remoteCoverUrls: List<String>
    ) {
        binding.detailTitle.text = title

        val platformParts = mutableListOf<String>()
        if (platformLabel.isNotBlank()) platformParts.add(platformLabel)
        metadata?.releaseYear?.let { platformParts.add(it.toString()) }
        binding.detailPlatformLine.text = platformParts.joinToString(" • ")

        val rating = metadata?.formattedRating
        if (!rating.isNullOrBlank()) {
            binding.detailRating.text = activity.getString(R.string.romm_meta_rating_value, rating)
            binding.detailRating.visibility = View.VISIBLE
        }

        binding.detailFileInfo.text = fileInfo

        var anyStructured = false
        fun bindRow(view: TextView, labelRes: Int, value: String) {
            if (value.isNotBlank()) {
                view.text = activity.getString(labelRes, value)
                view.visibility = View.VISIBLE
                anyStructured = true
            }
        }

        if (metadata != null) {
            bindRow(binding.detailGenres, R.string.romm_meta_genres, metadata.genres.joinToString(", "))

            val companyParts = mutableListOf<String>()
            if (metadata.developers.isNotEmpty()) {
                companyParts.add(metadata.developers.joinToString(", "))
            }
            if (metadata.publishers.isNotEmpty()) {
                val pubs = metadata.publishers.filterNot { it in metadata.developers }
                if (pubs.isNotEmpty()) companyParts.add(pubs.joinToString(", "))
            }
            if (companyParts.isEmpty() && metadata.companies.isNotEmpty()) {
                companyParts.add(metadata.companies.joinToString(", "))
            }
            bindRow(binding.detailCompanies, R.string.romm_meta_companies, companyParts.joinToString(" / "))

            bindRow(binding.detailFranchises, R.string.romm_meta_franchises, metadata.franchises.joinToString(", "))

            val regLangParts = mutableListOf<String>()
            if (metadata.regions.isNotEmpty()) regLangParts.add(metadata.regions.joinToString(", "))
            if (metadata.languages.isNotEmpty()) regLangParts.add(metadata.languages.joinToString(", "))
            if (!metadata.revision.isNullOrBlank()) regLangParts.add(metadata.revision)
            bindRow(binding.detailRegionLang, R.string.romm_meta_release_info, regLangParts.joinToString(" • "))

            val modeAgeParts = mutableListOf<String>()
            if (metadata.gameModes.isNotEmpty()) modeAgeParts.add(metadata.gameModes.joinToString(", "))
            if (metadata.ageRatings.isNotEmpty()) modeAgeParts.add(metadata.ageRatings.joinToString(", "))
            bindRow(binding.detailModesAge, R.string.romm_meta_modes_rating, modeAgeParts.joinToString(" • "))

            if (anyStructured) {
                binding.detailMetaContainer.visibility = View.VISIBLE
            }

            if (!metadata.summary.isNullOrBlank()) {
                binding.detailSummaryHeading.visibility = View.VISIBLE
                binding.detailSummary.text = metadata.summary
                binding.detailSummary.visibility = View.VISIBLE
            }

            if (!metadata.hasAnyMetadata) {
                binding.detailNoMetadata.visibility = View.VISIBLE
            }
        } else {
            binding.detailNoMetadata.visibility = View.VISIBLE
        }

        // Load cover art: disk cache first, then remote if configured
        binding.detailCover.setImageResource(fallbackIcon)
        val coverCache = RommCoverCache(activity)
        val cachedBmp = coverCache.loadBitmap(cachedCoverFileName, maxDimPx = 512)
        if (cachedBmp != null) {
            binding.detailCover.setImageBitmap(cachedBmp)
        }
        val tagKey = remoteCoverUrls.firstOrNull()
        if (tagKey != null && cachedBmp == null && RommPrefs.isConfigured(activity)) {
            binding.detailCover.tag = tagKey
            loader.execute {
                val cfg = RommPrefs.load(activity)
                if (!cfg.isConfigured) return@execute
                val client = RommClient(cfg)
                var decoded: android.graphics.Bitmap? = null
                for (url in remoteCoverUrls) {
                    val bytes = client.fetchCoverBytes(url) ?: continue
                    decoded = RommGameAdapter.decodeSampledBitmap(bytes, maxDimPx = 512)
                    if (decoded != null) break
                }
                val bmp = decoded ?: return@execute
                binding.detailCover.post {
                    if (binding.detailCover.tag == tagKey) {
                        binding.detailCover.setImageBitmap(bmp)
                    }
                }
            }
        }
    }

    internal fun fallbackIconFor(platformSlug: String, fileName: String): Int {
        val slug = platformSlug.lowercase()
        return when {
            slug.contains("gba") || slug.contains("advance") || fileName.endsWith(".gba", ignoreCase = true) ->
                R.drawable.ic_file_gba
            slug.contains("gbc") || slug.contains("color") || fileName.endsWith(".gbc", ignoreCase = true) ->
                R.drawable.ic_file_gbc
            else -> R.drawable.ic_file_dmg
        }
    }
}
