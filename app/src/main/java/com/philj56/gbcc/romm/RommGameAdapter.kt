package com.philj56.gbcc.romm

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.philj56.gbcc.R
import com.philj56.gbcc.databinding.EntryRommGameBinding
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class RommGameAdapter(
    private val isDownloaded: (RommRom) -> File?,
    private val loadCover: (String) -> ByteArray?,
    private val onActionClick: (RommRom, File?) -> Unit,
    private val onItemClick: (RommRom, File?) -> Unit,
    private val onItemLongClick: (RommRom, File?) -> Unit
) : RecyclerView.Adapter<RommGameAdapter.ViewHolder>() {

    private val items = mutableListOf<RommRom>()
    private val downloadProgress = mutableMapOf<Int, Int>() // romId -> 0..100 or -1 indeterminate
    private val coverCache = LruCache<String, Bitmap>(96)
    private val coverExecutor: ExecutorService = Executors.newFixedThreadPool(4)

    fun submitList(newItems: List<RommRom>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    fun appendItems(moreItems: List<RommRom>) {
        val start = items.size
        items.addAll(moreItems)
        notifyItemRangeInserted(start, moreItems.size)
    }

    fun currentItems(): List<RommRom> = items.toList()

    fun setDownloadProgress(romId: Int, percent: Int?) {
        if (percent == null) {
            downloadProgress.remove(romId)
        } else {
            downloadProgress[romId] = percent
        }
        val idx = items.indexOfFirst { it.id == romId }
        if (idx >= 0) {
            notifyItemChanged(idx)
        }
    }

    fun refreshRom(romId: Int) {
        val idx = items.indexOfFirst { it.id == romId }
        if (idx >= 0) {
            notifyItemChanged(idx)
        }
    }

    fun shutdown() {
        coverExecutor.shutdownNow()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = EntryRommGameBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ViewHolder(binding)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    inner class ViewHolder(private val binding: EntryRommGameBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(rom: RommRom) {
            val ctx = binding.root.context
            val localFile = isDownloaded(rom)
            val progress = downloadProgress[rom.id]

            binding.textGameTitle.text = rom.name
            val platformLabel = rom.platformDisplayName.ifBlank { rom.platformSlug.uppercase() }
            val metaLine = rom.metadata.compactSubtitle(platformLabel)
            binding.textGameMeta.text = metaLine.ifBlank { platformLabel }

            val detailParts = mutableListOf<String>()
            rom.metadata.primaryCompany?.let { detailParts.add(it) }
            if (rom.metadata.regions.isNotEmpty()) {
                detailParts.add(rom.metadata.regions.first())
            }
            detailParts.add(formatSize(rom.fsSizeBytes))
            if (localFile != null) {
                detailParts.add(ctx.getString(R.string.romm_downloaded_badge))
            }
            binding.textGameDetails.text = detailParts.joinToString(" • ")

            val summary = rom.metadata.summary
            if (!summary.isNullOrBlank()) {
                binding.textGameSummary.text = summary
                binding.textGameSummary.visibility = View.VISIBLE
            } else {
                binding.textGameSummary.visibility = View.GONE
            }

            if (progress != null) {
                binding.downloadProgress.visibility = View.VISIBLE
                if (progress < 0) {
                    binding.downloadProgress.isIndeterminate = true
                } else {
                    binding.downloadProgress.isIndeterminate = false
                    binding.downloadProgress.progress = progress
                }
                binding.buttonAction.isEnabled = false
                binding.buttonAction.text = ctx.getString(R.string.romm_downloading)
            } else {
                binding.downloadProgress.visibility = View.GONE
                binding.buttonAction.isEnabled = true
                binding.buttonAction.text = if (localFile != null) {
                    ctx.getString(R.string.romm_play)
                } else {
                    ctx.getString(R.string.romm_download)
                }
            }

            val fallbackRes = RommGameDetailDialog.fallbackIconFor(rom.platformSlug, rom.fsName)
            binding.imageCover.setImageResource(fallbackRes)
            val candidates = rom.coverCandidates(preferLarge = false)
            val cacheKey = candidates.firstOrNull()
            binding.imageCover.tag = cacheKey
            if (cacheKey != null) {
                val cached = coverCache.get(cacheKey)
                if (cached != null) {
                    binding.imageCover.setImageBitmap(cached)
                } else {
                    coverExecutor.execute {
                        var bmp: Bitmap? = null
                        for (candidateUrl in candidates) {
                            val bytes = loadCover(candidateUrl) ?: continue
                            bmp = decodeSampledBitmap(bytes, maxDimPx = 256)
                            if (bmp != null) break
                        }
                        val decoded = bmp ?: return@execute
                        coverCache.put(cacheKey, decoded)
                        binding.imageCover.post {
                            if (binding.imageCover.tag == cacheKey) {
                                binding.imageCover.setImageBitmap(decoded)
                            }
                        }
                    }
                }
            }

            binding.buttonAction.setOnClickListener {
                onActionClick(rom, localFile)
            }
            binding.root.setOnClickListener {
                onItemClick(rom, localFile)
            }
            binding.root.setOnLongClickListener {
                onItemLongClick(rom, localFile)
                true
            }
        }
    }

    companion object {
        internal fun decodeSampledBitmap(bytes: ByteArray, maxDimPx: Int): Bitmap? {
            return try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                var sampleSize = 1
                val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
                if (maxSide > maxDimPx && maxDimPx > 0) {
                    while ((maxSide / (sampleSize * 2)) >= maxDimPx) {
                        sampleSize *= 2
                    }
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            } catch (_: Exception) {
                null
            }
        }

        fun formatSize(bytes: Long): String {
            if (bytes <= 0L) return "—"
            val kb = bytes / 1024.0
            return if (kb < 1024.0) {
                String.format("%.0f KB", kb)
            } else {
                String.format("%.1f MB", kb / 1024.0)
            }
        }
    }
}
