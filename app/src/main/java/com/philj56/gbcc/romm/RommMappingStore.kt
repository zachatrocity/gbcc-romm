package com.philj56.gbcc.romm

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class RommMappingStore internal constructor(private val storeFile: File) {
    constructor(context: Context) : this(
        context.applicationContext.filesDir.resolve("romm_mappings.json")
    )

    companion object {
        private val lock = Any()
    }

    fun all(): List<RommMapping> = synchronized(lock) {
        readAllUnlocked()
    }

    fun allByLowerFileName(): Map<String, RommMapping> = synchronized(lock) {
        readAllUnlocked().associateBy { it.localFileName.lowercase() }
    }

    fun getByLocalFile(localFileName: String): RommMapping? = synchronized(lock) {
        readAllUnlocked().firstOrNull { it.localFileName.equals(localFileName, ignoreCase = true) }
    }

    fun getByRomId(romId: Int): RommMapping? = synchronized(lock) {
        readAllUnlocked().firstOrNull { it.romId == romId }
    }

    fun put(mapping: RommMapping) = synchronized(lock) {
        val list = readAllUnlocked().filterNot {
            it.localFileName.equals(mapping.localFileName, ignoreCase = true)
        }.toMutableList()
        list.add(mapping)
        writeAllUnlocked(list)
    }

    fun removeByLocalFile(localFileName: String) = synchronized(lock) {
        val list = readAllUnlocked().filterNot {
            it.localFileName.equals(localFileName, ignoreCase = true)
        }
        writeAllUnlocked(list)
    }

    fun renameLocalFile(oldFileName: String, newFileName: String) = synchronized(lock) {
        val list = readAllUnlocked().map {
            if (it.localFileName.equals(oldFileName, ignoreCase = true)) {
                it.copy(localFileName = newFileName)
            } else {
                it
            }
        }
        writeAllUnlocked(list)
    }

    private fun readAllUnlocked(): List<RommMapping> {
        if (!storeFile.exists()) return emptyList()
        return try {
            val arr = JSONArray(storeFile.readText())
            val out = ArrayList<RommMapping>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val localFileName = obj.optString("localFileName", "")
                val romId = obj.optInt("romId", -1)
                if (localFileName.isBlank() || romId <= 0) continue
                out.add(
                    RommMapping(
                        localFileName = localFileName,
                        romId = romId,
                        romName = obj.optString("romName", localFileName),
                        platformSlug = obj.optString("platformSlug", ""),
                        fsName = obj.optString("fsName", localFileName),
                        romMd5 = obj.optString("romMd5", "").ifBlank { null },
                        lastSyncedSaveId = if (obj.has("lastSyncedSaveId") && !obj.isNull("lastSyncedSaveId")) {
                            obj.optInt("lastSyncedSaveId")
                        } else null,
                        lastSyncedHash = obj.optString("lastSyncedHash", "").ifBlank { null },
                        lastSyncedAtMs = obj.optLong("lastSyncedAtMs", 0L),
                        platformDisplayName = obj.optString("platformDisplayName", ""),
                        metadata = RommMetadata.fromJson(obj.optJSONObject("metadata")),
                        coverFileName = obj.optString("coverFileName", "").ifBlank { null },
                        metadataUpdatedAtMs = obj.optLong("metadataUpdatedAtMs", 0L)
                    )
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeAllUnlocked(list: List<RommMapping>) {
        val arr = JSONArray()
        for (m in list) {
            val obj = JSONObject()
            obj.put("localFileName", m.localFileName)
            obj.put("romId", m.romId)
            obj.put("romName", m.romName)
            obj.put("platformSlug", m.platformSlug)
            obj.put("fsName", m.fsName)
            if (m.romMd5 != null) obj.put("romMd5", m.romMd5)
            if (m.lastSyncedSaveId != null) obj.put("lastSyncedSaveId", m.lastSyncedSaveId)
            if (m.lastSyncedHash != null) obj.put("lastSyncedHash", m.lastSyncedHash)
            obj.put("lastSyncedAtMs", m.lastSyncedAtMs)
            if (m.platformDisplayName.isNotBlank()) obj.put("platformDisplayName", m.platformDisplayName)
            if (m.metadata != null) obj.put("metadata", m.metadata.toJson())
            if (!m.coverFileName.isNullOrBlank()) obj.put("coverFileName", m.coverFileName)
            if (m.metadataUpdatedAtMs > 0L) obj.put("metadataUpdatedAtMs", m.metadataUpdatedAtMs)
            arr.put(obj)

        }
        val tmp = File(storeFile.parentFile, storeFile.name + ".tmp")
        tmp.writeText(arr.toString(2))
        if (!tmp.renameTo(storeFile)) {
            storeFile.writeText(arr.toString(2))
            tmp.delete()
        }
    }
}
