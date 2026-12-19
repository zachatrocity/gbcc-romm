package com.philj56.gbcc.romm

data class RommConfig(
    val serverUrl: String,
    val username: String,
    val password: String,
    val autoSyncSaves: Boolean = true
) {
    val isConfigured: Boolean
        get() = serverUrl.isNotBlank()
}

data class RommPlatform(
    val id: Int,
    val slug: String,
    val fsSlug: String,
    val name: String,
    val displayName: String,
    val romCount: Int
) {
    fun isGameBoyFamily(): Boolean {
        val slugs = setOf(
            "gb", "gbc", "sgb", "gba", "gameboy", "game-boy",
            "game-boy-color", "gameboy-color", "super-game-boy", "super-gameboy",
            "game-boy-advance", "gameboy-advance", "gba-sp"
        )
        if (slug.lowercase() in slugs || fsSlug.lowercase() in slugs) {
            return true
        }
        val lowerName = (displayName.ifBlank { name }).lowercase()
        return lowerName.contains("game boy") || lowerName.contains("gameboy")
    }

    fun isGba(): Boolean {
        val gbaSlugs = setOf("gba", "game-boy-advance", "gameboy-advance", "gba-sp")
        if (slug.lowercase() in gbaSlugs || fsSlug.lowercase() in gbaSlugs) {
            return true
        }
        val lowerName = (displayName.ifBlank { name }).lowercase()
        return lowerName.contains("game boy advance") || lowerName.contains("gameboy advance")
    }
}

private val SUPPORTED_ROM_REGEX = Regex(".*\\.(gbc?|gba)", RegexOption.IGNORE_CASE)

fun isSupportedRomFileName(name: String): Boolean = name.matches(SUPPORTED_ROM_REGEX)

fun isGbaFileName(name: String): Boolean = name.endsWith(".gba", ignoreCase = true)


data class RommRom(
    val id: Int,
    val name: String,
    val fsName: String,
    val fsNameNoExt: String,
    val fsExtension: String,
    val fsSizeBytes: Long,
    val platformId: Int,
    val platformSlug: String,
    val platformDisplayName: String,
    val coverUrl: String?,
    val crcHash: String?,
    val md5Hash: String?,
    val sha1Hash: String?
)

data class RommRomsPage(
    val items: List<RommRom>,
    val total: Int,
    val limit: Int,
    val offset: Int
)

data class RommSave(
    val id: Int,
    val romId: Int,
    val fileName: String,
    val fileExtension: String,
    val fileSizeBytes: Long,
    val updatedAt: String,
    val createdAt: String,
    val emulator: String?,
    val slot: String?,
    val contentHash: String?
)

data class RommMapping(
    val localFileName: String,
    val romId: Int,
    val romName: String,
    val platformSlug: String,
    val fsName: String,
    val romMd5: String? = null,
    val lastSyncedSaveId: Int? = null,
    val lastSyncedHash: String? = null,
    val lastSyncedAtMs: Long = 0L
)

data class RommConnectionResult(
    val serverVersion: String?,
    val username: String?,
    val totalPlatforms: Int,
    val gbPlatforms: Int
)
