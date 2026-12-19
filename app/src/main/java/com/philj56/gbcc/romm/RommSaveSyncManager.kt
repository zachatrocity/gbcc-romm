package com.philj56.gbcc.romm

import android.content.Context
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.zip.CRC32

data class LocalSaveInfo(
    val file: File,
    val exists: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val sha256: String?,
    val md5: String?
)

data class SaveSyncInspection(
    val mapping: RommMapping?,
    val localSave: LocalSaveInfo,
    val remoteSave: RommSave?
)

sealed class SaveSyncResult {
    data class Uploaded(val romName: String, val save: RommSave) : SaveSyncResult()
    data class Downloaded(val romName: String, val save: RommSave) : SaveSyncResult()
    data class UpToDate(val romName: String) : SaveSyncResult()
    data class NoSave(val romName: String) : SaveSyncResult()
    data class Unmatched(val romName: String) : SaveSyncResult()
    data class Error(val romName: String, val message: String) : SaveSyncResult()
}

data class BulkSyncSummary(
    val uploaded: Int,
    val downloaded: Int,
    val upToDate: Int,
    val unmatched: Int,
    val failed: Int
)

data class MetadataSyncSummary(
    val updated: Int,
    val alreadyFresh: Int,
    val unmatched: Int,
    val failed: Int
)

class RommSaveSyncManager(private val context: Context) {
    private val appContext = context.applicationContext
    private val mappingStore = RommMappingStore(appContext)
    private val coverCache = RommCoverCache(appContext)

    fun saveFileForRom(romFile: File): File {
        val saveDir = appContext.filesDir.resolve("saves")
        saveDir.mkdirs()
        return saveDir.resolve("${romFile.nameWithoutExtension}.sav")
    }

    fun getLocalSaveInfo(romFile: File): LocalSaveInfo {
        return buildLocalSaveInfo(romFile, saveFileForRom(romFile))
    }

    private fun requireClient(): RommClient {
        val cfg = RommPrefs.load(appContext)
        if (!cfg.isConfigured) {
            throw IllegalStateException("RomM server is not configured")
        }
        return RommClient(cfg)
    }

    fun resolveMapping(romFile: File, client: RommClient = requireClient()): RommMapping? {
        mappingStore.getByLocalFile(romFile.name)?.let { return it }
        if (!romFile.exists()) return null

        // 1. Try exact hash match against RomM (/api/roms/by-hash)
        val (md5, crc) = computeMd5AndCrc32(romFile)
        val byHash = try {
            client.findRomByHash(md5 = md5, crc32 = crc)
        } catch (_: Exception) {
            null
        }
        if (byHash != null) {
            return saveMatchedMapping(romFile, byHash, md5, client)
        }

        // 2. Fallback: search by filename stem within Game Boy family platforms
        val gbPlatformIds = try {
            client.getPlatforms().filter { it.isGameBoyFamily() }.map { it.id }
        } catch (_: Exception) {
            emptyList()
        }
        val page = try {
            client.searchRoms(romFile.nameWithoutExtension, gbPlatformIds, limit = 10, offset = 0)
        } catch (_: Exception) {
            return null
        }
        val exact = page.items.firstOrNull {
            it.fsNameNoExt.equals(romFile.nameWithoutExtension, ignoreCase = true) ||
                it.name.equals(romFile.nameWithoutExtension, ignoreCase = true)
        }
        if (exact != null) {
            return saveMatchedMapping(romFile, exact, md5, client)
        }
        return null
    }

    private fun saveMatchedMapping(
        romFile: File,
        rom: RommRom,
        md5: String?,
        client: RommClient,
        existing: RommMapping? = null
    ): RommMapping {
        val cachedCover = if (existing?.coverFileName != null && coverCache.getCoverFile(existing.coverFileName) != null) {
            existing.coverFileName
        } else {
            coverCache.downloadAndCacheCover(client, rom)
        }
        val mapping = RommMapping(
            localFileName = romFile.name,
            romId = rom.id,
            romName = rom.name,
            platformSlug = rom.platformSlug,
            fsName = rom.fsName,
            romMd5 = md5 ?: existing?.romMd5,
            lastSyncedSaveId = existing?.lastSyncedSaveId,
            lastSyncedHash = existing?.lastSyncedHash,
            lastSyncedAtMs = existing?.lastSyncedAtMs ?: 0L,
            platformDisplayName = rom.platformDisplayName,
            metadata = rom.metadata,
            coverFileName = cachedCover,
            metadataUpdatedAtMs = System.currentTimeMillis()
        )
        mappingStore.put(mapping)
        return mapping
    }

    fun syncMetadataForLocalRom(
        romFile: File,
        forceRefresh: Boolean = false,
        client: RommClient = requireClient()
    ): RommMapping? {
        val existing = mappingStore.getByLocalFile(romFile.name)
        if (existing != null) {
            val hasCover = existing.coverFileName != null && coverCache.getCoverFile(existing.coverFileName) != null
            if (!forceRefresh && existing.metadata != null && existing.metadataUpdatedAtMs > 0L && (hasCover || existing.metadata.coverUrl.isNullOrBlank())) {
                return existing
            }
            val freshRom = try {
                client.getRom(existing.romId)
            } catch (_: Exception) {
                null
            }
            if (freshRom != null) {
                val cachedCover = if (!forceRefresh && hasCover) {
                    existing.coverFileName
                } else {
                    coverCache.downloadAndCacheCover(client, freshRom) ?: existing.coverFileName
                }
                val updated = existing.copy(
                    romName = freshRom.name,
                    platformSlug = freshRom.platformSlug.ifBlank { existing.platformSlug },
                    platformDisplayName = freshRom.platformDisplayName.ifBlank { existing.platformDisplayName },
                    fsName = freshRom.fsName.ifBlank { existing.fsName },
                    metadata = freshRom.metadata,
                    coverFileName = cachedCover,
                    metadataUpdatedAtMs = System.currentTimeMillis()
                )
                mappingStore.put(updated)
                return updated
            }
            return existing
        }
        return resolveMapping(romFile, client)
    }

    private fun collectLocalRoms(baseDir: File): List<File> {
        return baseDir.walkTopDown()
            .filter { it.isFile && isSupportedRomFileName(it.name) }
            .filterNot { it.name.equals("Tutorial.gbc", ignoreCase = true) }
            .toList()
    }

    fun syncAllLocalMetadata(baseDir: File, forceRefresh: Boolean = false): MetadataSyncSummary {
        val client = requireClient()
        val roms = collectLocalRoms(baseDir)
        var updated = 0
        var alreadyFresh = 0
        var unmatched = 0
        var failed = 0
        for (rom in roms) {
            try {
                val before = mappingStore.getByLocalFile(rom.name)
                val hadFresh = !forceRefresh && before?.metadata != null && before.metadataUpdatedAtMs > 0L &&
                    (before.coverFileName == null || coverCache.getCoverFile(before.coverFileName) != null)
                val after = syncMetadataForLocalRom(rom, forceRefresh = forceRefresh, client = client)
                when {
                    after == null -> unmatched++
                    hadFresh && after.metadataUpdatedAtMs == before?.metadataUpdatedAtMs -> alreadyFresh++
                    else -> updated++
                }
            } catch (_: Exception) {
                failed++
            }
        }
        return MetadataSyncSummary(updated, alreadyFresh, unmatched, failed)
    }

    fun inspectSyncStatus(romFile: File): SaveSyncInspection {
        val client = requireClient()
        val local = getLocalSaveInfo(romFile)
        val mapping = resolveMapping(romFile, client)
        val remoteSave = if (mapping != null) {
            client.getSaves(mapping.romId).firstOrNull()
        } else null
        return SaveSyncInspection(mapping, local, remoteSave)
    }

    fun uploadSave(romFile: File): SaveSyncResult {
        val displayName = romFile.nameWithoutExtension
        return try {
            val client = requireClient()
            val local = getLocalSaveInfo(romFile)
            if (!local.exists) {
                return SaveSyncResult.NoSave(displayName)
            }
            val mapping = resolveMapping(romFile, client)
                ?: return SaveSyncResult.Unmatched(displayName)

            val emulatorTag = if (isGbaFileName(romFile.name)) "mgba" else "gbcc"
            val remoteSaves = client.getSaves(mapping.romId)
            val existing = remoteSaves.firstOrNull {
                it.emulator.equals(emulatorTag, ignoreCase = true) ||
                    it.emulator.equals("gbcc", ignoreCase = true) ||
                    it.emulator.equals("mgba", ignoreCase = true) ||
                    it.fileName.equals(local.file.name, ignoreCase = true)
            } ?: remoteSaves.firstOrNull()

            val uploaded = client.uploadSave(
                mapping.romId,
                local.file,
                existing?.id,
                emulator = emulatorTag
            )
            val hash = local.sha256
            mappingStore.put(
                mapping.copy(
                    lastSyncedSaveId = uploaded.id,
                    lastSyncedHash = hash,
                    lastSyncedAtMs = System.currentTimeMillis()
                )
            )
            SaveSyncResult.Uploaded(mapping.romName, uploaded)
        } catch (e: Exception) {
            SaveSyncResult.Error(displayName, e.message ?: "Upload failed")
        }
    }

    fun downloadSave(romFile: File): SaveSyncResult {
        val displayName = romFile.nameWithoutExtension
        return try {
            val client = requireClient()
            val mapping = resolveMapping(romFile, client)
                ?: return SaveSyncResult.Unmatched(displayName)
            val remote = client.getSaves(mapping.romId).firstOrNull()
                ?: return SaveSyncResult.NoSave(mapping.romName)
            val dest = saveFileForRom(romFile)
            client.downloadSave(remote, dest)
            val hash = computeHash(dest, "SHA-256")
            mappingStore.put(
                mapping.copy(
                    lastSyncedSaveId = remote.id,
                    lastSyncedHash = hash,
                    lastSyncedAtMs = System.currentTimeMillis()
                )
            )
            SaveSyncResult.Downloaded(mapping.romName, remote)
        } catch (e: Exception) {
            SaveSyncResult.Error(displayName, e.message ?: "Download failed")
        }
    }

    fun smartSync(romFile: File): SaveSyncResult {
        val displayName = romFile.nameWithoutExtension
        return try {
            val client = requireClient()
            val mapping = resolveMapping(romFile, client)
                ?: return SaveSyncResult.Unmatched(displayName)
            val local = getLocalSaveInfo(romFile)
            val remote = client.getSaves(mapping.romId).firstOrNull()

            when {
                !local.exists && remote == null -> SaveSyncResult.NoSave(mapping.romName)
                local.exists && remote == null -> uploadSave(romFile)
                !local.exists && remote != null -> downloadSave(romFile)
                else -> {
                    val remoteSave = remote!!
                    // Check if content hash matches (RomM uses SHA-256 or MD5 depending on version)
                    val remoteHash = remoteSave.contentHash?.lowercase()
                    if (remoteHash != null && (
                            remoteHash == local.sha256?.lowercase() ||
                            remoteHash == local.md5?.lowercase()
                        )
                    ) {
                        return SaveSyncResult.UpToDate(mapping.romName)
                    }
                    if (mapping.lastSyncedSaveId == remoteSave.id &&
                        mapping.lastSyncedHash != null &&
                        mapping.lastSyncedHash == local.sha256
                    ) {
                        return SaveSyncResult.UpToDate(mapping.romName)
                    }

                    val remoteTs = RommClient.parseIsoTimestamp(
                        remoteSave.updatedAt.ifBlank { remoteSave.createdAt }
                    )
                    // 2-second grace window for filesystem timestamp precision
                    if (local.lastModifiedMs >= remoteTs - 2000L) {
                        uploadSave(romFile)
                    } else {
                        downloadSave(romFile)
                    }
                }
            }
        } catch (e: Exception) {
            SaveSyncResult.Error(displayName, e.message ?: "Sync failed")
        }
    }

    fun uploadSaveIfLinked(romFile: File): SaveSyncResult {
        val cfg = RommPrefs.load(appContext)
        if (!cfg.isConfigured || !cfg.autoSyncSaves) {
            return SaveSyncResult.UpToDate(romFile.nameWithoutExtension)
        }
        val local = getLocalSaveInfo(romFile)
        if (!local.exists) {
            return SaveSyncResult.NoSave(romFile.nameWithoutExtension)
        }
        val mapping = mappingStore.getByLocalFile(romFile.name) ?: return SaveSyncResult.Unmatched(romFile.nameWithoutExtension)
        if (mapping.lastSyncedHash != null && mapping.lastSyncedHash == local.sha256) {
            return SaveSyncResult.UpToDate(mapping.romName)
        }
        return uploadSave(romFile)
    }

    fun syncAllLocalRoms(
        baseDir: File,
        onProgress: ((done: Int, total: Int, currentName: String) -> Unit)? = null
    ): BulkSyncSummary {
        val roms = collectLocalRoms(baseDir)


        var uploaded = 0
        var downloaded = 0
        var upToDate = 0
        var unmatched = 0
        var failed = 0

        roms.forEachIndexed { idx, rom ->
            onProgress?.invoke(idx + 1, roms.size, rom.nameWithoutExtension)
            when (smartSync(rom)) {
                is SaveSyncResult.Uploaded -> uploaded++
                is SaveSyncResult.Downloaded -> downloaded++
                is SaveSyncResult.UpToDate, is SaveSyncResult.NoSave -> upToDate++
                is SaveSyncResult.Unmatched -> unmatched++
                is SaveSyncResult.Error -> failed++
            }
        }
        return BulkSyncSummary(uploaded, downloaded, upToDate, unmatched, failed)
    }

    companion object {
        fun buildLocalSaveInfo(romFile: File, sav: File): LocalSaveInfo {
            if (!sav.exists() || (isGbaFileName(romFile.name) && isBlankGbaSave(sav))) {
                return LocalSaveInfo(sav, false, 0L, 0L, null, null)
            }
            return LocalSaveInfo(
                file = sav,
                exists = true,
                sizeBytes = sav.length(),
                lastModifiedMs = sav.lastModified(),
                sha256 = computeHash(sav, "SHA-256"),
                md5 = computeHash(sav, "MD5")
            )
        }

        fun isBlankGbaSave(file: File): Boolean {
            if (!file.exists()) return true
            val size = file.length()
            if (size == 0L) return true
            val chipBytes = if (size > 16L && size % 512L == 16L) size - 16L else size
            FileInputStream(file).use { fis ->
                val buf = ByteArray(16 * 1024)
                var remaining = chipBytes
                while (remaining > 0L) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val read = fis.read(buf, 0, toRead)
                    if (read <= 0) break
                    for (i in 0 until read) {
                        if (buf[i] != 0xFF.toByte()) {
                            return false
                        }
                    }
                    remaining -= read
                }
            }
            return true
        }

        fun computeMd5AndCrc32(file: File): Pair<String, String> {
            val md = MessageDigest.getInstance("MD5")
            val crc = CRC32()
            FileInputStream(file).use { fis ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val read = fis.read(buf)
                    if (read <= 0) break
                    md.update(buf, 0, read)
                    crc.update(buf, 0, read)
                }
            }
            val md5Hex = md.digest().joinToString("") { "%02x".format(it) }
            val crcHex = "%08x".format(crc.value)
            return md5Hex to crcHex
        }

        fun computeHash(file: File, algorithm: String): String {
            val md = MessageDigest.getInstance(algorithm)
            FileInputStream(file).use { fis ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val read = fis.read(buf)
                    if (read <= 0) break
                    md.update(buf, 0, read)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        fun computeCrc32(file: File): String {
            val crc = CRC32()
            FileInputStream(file).use { fis ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val read = fis.read(buf)
                    if (read <= 0) break
                    crc.update(buf, 0, read)
                }
            }
            return "%08x".format(crc.value)
        }
    }
}
