package com.philj56.gbcc.romm

import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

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

enum class RommSortOption(val orderBy: String, val orderDir: String) {
    NAME_ASC("name", "asc"),
    RATING_DESC("average_rating", "desc"),
    RELEASE_DESC("first_release_date", "desc"),
    RELEASE_ASC("first_release_date", "asc")
}

private val SUPPORTED_ROM_REGEX = Regex(".*\\.(gbc?|gba)", RegexOption.IGNORE_CASE)

fun isSupportedRomFileName(name: String): Boolean = name.matches(SUPPORTED_ROM_REGEX)

fun isGbaFileName(name: String): Boolean = name.endsWith(".gba", ignoreCase = true)

data class RommMetadata(
    val summary: String? = null,
    val genres: List<String> = emptyList(),
    val franchises: List<String> = emptyList(),
    val companies: List<String> = emptyList(),
    val developers: List<String> = emptyList(),
    val publishers: List<String> = emptyList(),
    val gameModes: List<String> = emptyList(),
    val ageRatings: List<String> = emptyList(),
    val regions: List<String> = emptyList(),
    val languages: List<String> = emptyList(),
    val revision: String? = null,
    val firstReleaseDateMs: Long? = null,
    val averageRating: Double? = null,
    val coverUrl: String? = null,
    val largeCoverUrl: String? = null,
    val remoteCoverUrl: String? = null,
    val isIdentified: Boolean = false
) {
    fun coverCandidates(preferLarge: Boolean = false): List<String> {
        val ordered = if (preferLarge) {
            listOf(largeCoverUrl, remoteCoverUrl, coverUrl)
        } else {
            listOf(coverUrl, remoteCoverUrl, largeCoverUrl)
        }
        return ordered.mapNotNull { it?.trim()?.takeIf { s -> s.isNotEmpty() } }.distinct()
    }
    val releaseYear: Int?
        get() {
            val ms = firstReleaseDateMs ?: return null
            if (ms == 0L) return null
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
            cal.timeInMillis = ms
            val year = cal.get(Calendar.YEAR)
            return if (year in 1970..2100) year else null
        }

    val primaryCompany: String?
        get() = developers.firstOrNull()
            ?: publishers.firstOrNull()
            ?: companies.firstOrNull()

    val formattedRating: String?
        get() {
            val rating = averageRating ?: return null
            if (rating.isNaN() || rating <= 0.0) return null
            return if (rating <= 10.0) {
                String.format(Locale.US, "%.1f/10", rating)
            } else {
                "${rating.roundToInt()}/100"
            }
        }

    val shortRating: String?
        get() {
            val rating = averageRating ?: return null
            if (rating.isNaN() || rating <= 0.0) return null
            return if (rating <= 10.0) {
                String.format(Locale.US, "★ %.1f", rating)
            } else {
                "★ ${rating.roundToInt()}"
            }
        }

    val hasAnyMetadata: Boolean
        get() = !summary.isNullOrBlank() ||
            genres.isNotEmpty() ||
            franchises.isNotEmpty() ||
            companies.isNotEmpty() ||
            developers.isNotEmpty() ||
            publishers.isNotEmpty() ||
            gameModes.isNotEmpty() ||
            ageRatings.isNotEmpty() ||
            regions.isNotEmpty() ||
            languages.isNotEmpty() ||
            !revision.isNullOrBlank() ||
            releaseYear != null ||
            shortRating != null

    fun compactSubtitle(platformLabel: String? = null): String {
        val parts = mutableListOf<String>()
        if (!platformLabel.isNullOrBlank()) {
            parts.add(platformLabel)
        }
        releaseYear?.let { parts.add(it.toString()) }
        genres.firstOrNull()?.let { parts.add(it) }
        shortRating?.let { parts.add(it) }
        if (parts.size <= 1 && regions.isNotEmpty()) {
            parts.add(regions.first())
        }
        return parts.joinToString(" • ")
    }

    fun matchesQuery(query: String): Boolean {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return true
        val tokens = q.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val haystack = buildString {
            append(summary.orEmpty()).append(' ')
            append(genres.joinToString(" ")).append(' ')
            append(franchises.joinToString(" ")).append(' ')
            append(companies.joinToString(" ")).append(' ')
            append(developers.joinToString(" ")).append(' ')
            append(publishers.joinToString(" ")).append(' ')
            append(gameModes.joinToString(" ")).append(' ')
            append(ageRatings.joinToString(" ")).append(' ')
            append(regions.joinToString(" ")).append(' ')
            append(languages.joinToString(" ")).append(' ')
            append(revision.orEmpty()).append(' ')
            releaseYear?.let { append(it) }
        }.lowercase(Locale.ROOT)
        return tokens.all { haystack.contains(it) }
    }

    fun toJson(): JSONObject {
        return JSONObject().apply {
            if (!summary.isNullOrBlank()) put("summary", summary)
            if (genres.isNotEmpty()) put("genres", JSONArray(genres))
            if (franchises.isNotEmpty()) put("franchises", JSONArray(franchises))
            if (companies.isNotEmpty()) put("companies", JSONArray(companies))
            if (developers.isNotEmpty()) put("developers", JSONArray(developers))
            if (publishers.isNotEmpty()) put("publishers", JSONArray(publishers))
            if (gameModes.isNotEmpty()) put("gameModes", JSONArray(gameModes))
            if (ageRatings.isNotEmpty()) put("ageRatings", JSONArray(ageRatings))
            if (regions.isNotEmpty()) put("regions", JSONArray(regions))
            if (languages.isNotEmpty()) put("languages", JSONArray(languages))
            if (!revision.isNullOrBlank()) put("revision", revision)
            if (firstReleaseDateMs != null) put("firstReleaseDateMs", firstReleaseDateMs)
            if (averageRating != null && !averageRating.isNaN()) put("averageRating", averageRating)
            if (!coverUrl.isNullOrBlank()) put("coverUrl", coverUrl)
            if (!largeCoverUrl.isNullOrBlank()) put("largeCoverUrl", largeCoverUrl)
            if (!remoteCoverUrl.isNullOrBlank()) put("remoteCoverUrl", remoteCoverUrl)
            put("isIdentified", isIdentified)
        }
    }

    companion object {
        fun normalizeReleaseDateMs(raw: Long?): Long? {
            if (raw == null || raw == 0L) return null
            // RomM 5.x stores milliseconds, while older RomM 3.x/4.x/IGDB values can be in seconds.
            return if (kotlin.math.abs(raw) < 10_000_000_000L) raw * 1000L else raw
        }

        fun fromJson(obj: JSONObject?): RommMetadata? {
            if (obj == null) return null
            fun readStrings(key: String): List<String> {
                val arr = obj.optJSONArray(key) ?: return emptyList()
                val out = ArrayList<String>(arr.length())
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i, "").trim()
                    if (v.isNotEmpty()) out.add(v)
                }
                return out
            }
            val releaseDate = if (obj.has("firstReleaseDateMs") && !obj.isNull("firstReleaseDateMs")) {
                normalizeReleaseDateMs(obj.optLong("firstReleaseDateMs"))
            } else null
            val rating = if (obj.has("averageRating") && !obj.isNull("averageRating")) {
                obj.optDouble("averageRating").takeIf { !it.isNaN() && it > 0.0 }
            } else null
            return RommMetadata(
                summary = obj.optString("summary", "").ifBlank { null },
                genres = readStrings("genres"),
                franchises = readStrings("franchises"),
                companies = readStrings("companies"),
                developers = readStrings("developers"),
                publishers = readStrings("publishers"),
                gameModes = readStrings("gameModes"),
                ageRatings = readStrings("ageRatings"),
                regions = readStrings("regions"),
                languages = readStrings("languages"),
                revision = obj.optString("revision", "").ifBlank { null },
                firstReleaseDateMs = releaseDate,
                averageRating = rating,
                coverUrl = obj.optString("coverUrl", "").ifBlank { null },
                largeCoverUrl = obj.optString("largeCoverUrl", "").ifBlank { null },
                remoteCoverUrl = obj.optString("remoteCoverUrl", "").ifBlank { null },
                isIdentified = obj.optBoolean("isIdentified", false)
            )
        }
    }
}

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
    val sha1Hash: String?,
    val largeCoverUrl: String? = null,
    val metadata: RommMetadata = RommMetadata()
) {
    fun coverCandidates(preferLarge: Boolean = false): List<String> {
        val ordered = if (preferLarge) {
            listOf(largeCoverUrl, metadata.largeCoverUrl, metadata.remoteCoverUrl, coverUrl, metadata.coverUrl)
        } else {
            listOf(coverUrl, metadata.coverUrl, metadata.remoteCoverUrl, largeCoverUrl, metadata.largeCoverUrl)
        }
        return ordered.mapNotNull { it?.trim()?.takeIf { s -> s.isNotEmpty() } }.distinct()
    }
}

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
    val lastSyncedAtMs: Long = 0L,
    val platformDisplayName: String = "",
    val metadata: RommMetadata? = null,
    val coverFileName: String? = null,
    val metadataUpdatedAtMs: Long = 0L
) {
    fun matchesLocalSearch(query: String): Boolean {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return true
        val tokens = q.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val baseHaystack = listOf(localFileName, romName, platformSlug, platformDisplayName, fsName)
            .joinToString(" ")
            .lowercase(Locale.ROOT)
        if (tokens.all { baseHaystack.contains(it) }) return true
        val meta = metadata ?: return false
        val combined = buildString {
            append(baseHaystack).append(' ')
            append(meta.summary.orEmpty()).append(' ')
            append(meta.genres.joinToString(" ")).append(' ')
            append(meta.franchises.joinToString(" ")).append(' ')
            append(meta.companies.joinToString(" ")).append(' ')
            append(meta.developers.joinToString(" ")).append(' ')
            append(meta.publishers.joinToString(" ")).append(' ')
            append(meta.regions.joinToString(" ")).append(' ')
            append(meta.languages.joinToString(" ")).append(' ')
            append(meta.revision.orEmpty()).append(' ')
            meta.releaseYear?.let { append(it) }
        }.lowercase(Locale.ROOT)
        return tokens.all { combined.contains(it) }
    }
}

data class RommConnectionResult(
    val serverVersion: String?,
    val username: String?,
    val totalPlatforms: Int,
    val gbPlatforms: Int
)
