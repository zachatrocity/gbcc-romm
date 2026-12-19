package com.philj56.gbcc.main

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.philj56.gbcc.R
import com.philj56.gbcc.romm.RommCoverCache
import com.philj56.gbcc.romm.RommMapping
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class FileAdapter(
    private val onClick: (File, View) -> Unit,
    private val onLongClick: (File, View) -> Unit,
    private val onInfoClick: (File, RommMapping?) -> Unit = { _, _ -> }
) :
    ListAdapter<File, FileAdapter.FileViewHolder>(FileDiffCallback) {

    val selected = HashSet<File>()
    private var mappingsByLowerName: Map<String, RommMapping> = emptyMap()
    private var coverCache: RommCoverCache? = null
    private val coverExecutor: ExecutorService = Executors.newFixedThreadPool(2)

    fun updateMetadata(mappings: Map<String, RommMapping>, cache: RommCoverCache) {
        mappingsByLowerName = mappings
        coverCache = cache
        notifyDataSetChanged()
    }

    fun mappingFor(file: File): RommMapping? {
        if (file.isDirectory) return null
        return mappingsByLowerName[file.name.lowercase()]
    }

    fun shutdown() {
        coverExecutor.shutdownNow()
    }

    class FileViewHolder(
        itemView: View,
        private val adapter: FileAdapter,
        val onClick: (File, View) -> Unit,
        val onLongClick: (File, View) -> Unit,
        val onInfoClick: (File, RommMapping?) -> Unit
    ) : RecyclerView.ViewHolder(itemView) {
        private val textView = itemView.findViewById<TextView>(R.id.fileEntry)
        private val metaView = itemView.findViewById<TextView>(R.id.fileMeta)
        private val imageView = itemView.findViewById<ImageView>(R.id.fileIcon)
        private val infoButton = itemView.findViewById<ImageButton>(R.id.fileInfoButton)
        private var currentFile: File? = null

        init {
            itemView.setOnClickListener {
                currentFile?.let {
                    onClick(it, itemView)
                }
            }
            itemView.setOnLongClickListener {
                currentFile?.let {
                    onLongClick(it, itemView)
                }
                return@setOnLongClickListener true
            }
            infoButton.setOnClickListener {
                currentFile?.let { file ->
                    onInfoClick(file, adapter.mappingFor(file))
                }
            }
        }

        fun bind(file: File) {
            currentFile = file
            itemView.isActivated = file in adapter.selected

            if (file.isDirectory) {
                imageView.tag = null
                imageView.scaleType = ImageView.ScaleType.FIT_CENTER
                imageView.setImageResource(R.drawable.ic_folder_34dp)
                textView.text = file.nameWithoutExtension
                metaView.visibility = View.GONE
                infoButton.visibility = View.GONE
                return
            }

            val mapping = adapter.mappingFor(file)
            val fallbackIcon = when (file.extension.lowercase()) {
                "gba" -> R.drawable.ic_file_gba
                "gbc" -> R.drawable.ic_file_gbc
                "gb" -> R.drawable.ic_file_dmg
                else -> R.drawable.ic_folder_34dp
            }

            imageView.clearColorFilter()
            imageView.scaleType = ImageView.ScaleType.FIT_CENTER
            imageView.setImageResource(fallbackIcon)
            val coverFileName = mapping?.coverFileName
            imageView.tag = coverFileName

            val cache = adapter.coverCache
            if (!coverFileName.isNullOrBlank() && cache != null) {
                adapter.coverExecutor.execute {
                    val bmp = cache.loadBitmap(coverFileName, maxDimPx = 192) ?: return@execute
                    imageView.post {
                        if (imageView.tag == coverFileName) {
                            imageView.scaleType = ImageView.ScaleType.CENTER_CROP
                            imageView.setImageBitmap(bmp)
                        }
                    }
                }
            }

            textView.text = mapping?.romName?.ifBlank { null } ?: file.nameWithoutExtension

            val platformLabel = mapping?.platformDisplayName?.ifBlank { null }
                ?: file.extension.uppercase()
            val subtitle = mapping?.metadata?.compactSubtitle(platformLabel).orEmpty()
            if (subtitle.isNotBlank()) {
                metaView.text = subtitle
                metaView.visibility = View.VISIBLE
            } else {
                metaView.visibility = View.GONE
            }

            infoButton.visibility = if (adapter.selected.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private object FileDiffCallback : DiffUtil.ItemCallback<File>() {
        override fun areItemsTheSame(oldItem: File, newItem: File): Boolean {
            return oldItem == newItem
        }

        override fun areContentsTheSame(oldItem: File, newItem: File): Boolean {
            return oldItem == newItem
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FileViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.entry_file, parent, false)
        return FileViewHolder(view, this, onClick, onLongClick, onInfoClick)
    }

    override fun onBindViewHolder(holder: FileViewHolder, position: Int) {
        holder.bind(getItem(position))
    }
}
