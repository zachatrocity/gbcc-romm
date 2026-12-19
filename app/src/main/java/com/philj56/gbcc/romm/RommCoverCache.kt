package com.philj56.gbcc.romm

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.File
import java.io.FileOutputStream

class RommCoverCache(context: Context) {
    private val cacheDir: File = context.applicationContext.filesDir.resolve("romm_covers").apply {
        mkdirs()
    }

    companion object {
        private val memoryCache = LruCache<String, Bitmap>(96)

        fun clearMemoryCache() {
            memoryCache.evictAll()
        }
    }

    fun getCoverFile(coverFileName: String?): File? {
        if (coverFileName.isNullOrBlank()) return null
        val file = File(cacheDir, coverFileName)
        return if (file.exists() && file.length() > 0L) file else null
    }

    fun saveCover(romId: Int, bytes: ByteArray): String? {
        if (bytes.isEmpty()) return null
        val fileName = "rom_$romId.img"
        val target = File(cacheDir, fileName)
        val tmp = File(cacheDir, "$fileName.tmp")
        return try {
            FileOutputStream(tmp).use { it.write(bytes) }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            evictKeyPrefix(fileName)
            fileName
        } catch (_: Exception) {
            tmp.delete()
            null
        }
    }

    fun downloadAndCacheCover(client: RommClient, rom: RommRom): String? {
        val candidates = rom.coverCandidates(preferLarge = false)
        if (candidates.isEmpty()) return null
        for (url in candidates) {
            val bytes = client.fetchCoverBytes(url) ?: continue
            if (isValidImageBytes(bytes)) {
                return saveCover(rom.id, bytes)
            }
        }
        return null
    }

    private fun isValidImageBytes(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            opts.outWidth > 0 && opts.outHeight > 0
        } catch (_: Exception) {
            false
        }
    }

    fun loadBitmap(coverFileName: String?, maxDimPx: Int = 256): Bitmap? {
        if (coverFileName.isNullOrBlank()) return null
        val cacheKey = "$coverFileName@$maxDimPx"
        memoryCache.get(cacheKey)?.let { return it }
        val file = getCoverFile(coverFileName) ?: return null
        val bmp = decodeSampledFile(file, maxDimPx) ?: return null
        memoryCache.put(cacheKey, bmp)
        return bmp
    }

    fun deleteCover(coverFileName: String?) {
        if (coverFileName.isNullOrBlank()) return
        evictKeyPrefix(coverFileName)
        File(cacheDir, coverFileName).delete()
    }

    private fun evictKeyPrefix(fileName: String) {
        val snapshot = memoryCache.snapshot().keys.filter { it.startsWith("$fileName@") }
        for (k in snapshot) {
            memoryCache.remove(k)
        }
    }

    private fun decodeSampledFile(file: File, maxDimPx: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sampleSize = 1
            val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
            if (maxSide > maxDimPx && maxDimPx > 0) {
                while ((maxSide / (sampleSize * 2)) >= maxDimPx) {
                    sampleSize *= 2
                }
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        } catch (_: Exception) {
            null
        }
    }
}
