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
    private val onItemLongClick: (RommRom, File?) -> Unit
) : RecyclerView.Adapter<RommGameAdapter.ViewHolder>() {

    private val items = mutableListOf<RommRom>()
    private val downloadProgress = mutableMapOf<Int, Int>() // romId -> 0..100 or -1 indeterminate
    private val coverCache = LruCache<String, Bitmap>(64)
    private val coverExecutor: ExecutorService = Executors.newFixedThreadPool(3)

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
            val sizeStr = formatSize(rom.fsSizeBytes)
            val platformLabel = rom.platformDisplayName.ifBlank { rom.platformSlug.uppercase() }
            binding.textGameMeta.text = if (localFile != null) {
                "$platformLabel • $sizeStr • ${ctx.getString(R.string.romm_downloaded_badge)}"
            } else {
                "$platformLabel • $sizeStr"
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

            // Cover art with graceful fallback
            val fallbackRes = if (rom.platformSlug.lowercase().contains("gbc") ||
                rom.fsName.endsWith(".gbc", ignoreCase = true)
            ) {
                R.drawable.ic_file_gbc
            } else {
                R.drawable.ic_file_dmg
            }
            binding.imageCover.setImageResource(fallbackRes)
            binding.imageCover.tag = rom.coverUrl
            val coverUrl = rom.coverUrl
            if (!coverUrl.isNullOrBlank()) {
                val cached = coverCache.get(coverUrl)
                if (cached != null) {
                    binding.imageCover.setImageBitmap(cached)
                } else {
                    coverExecutor.execute {
                        val bytes = loadCover(coverUrl) ?: return@execute
                        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@execute
                        coverCache.put(coverUrl, bmp)
                        binding.imageCover.post {
                            if (binding.imageCover.tag == coverUrl) {
                                binding.imageCover.setImageBitmap(bmp)
                            }
                        }
                    }
                }
            }

            binding.buttonAction.setOnClickListener {
                onActionClick(rom, localFile)
            }
            binding.root.setOnClickListener {
                if (progress == null) {
                    onActionClick(rom, localFile)
                }
            }
            binding.root.setOnLongClickListener {
                onItemLongClick(rom, localFile)
                true
            }
        }
    }

    companion object {
        fun formatSize(bytes: Long): String {
            if (bytes <= 0L) return "—"
            val kb = bytes / 1024.0
            return if (kb < 1024.0) {
                String.format("%.0f KB", kb)
            } else {
                String.format("%.2f MB", kb / 1024.0)
            }
        }
    }
}
