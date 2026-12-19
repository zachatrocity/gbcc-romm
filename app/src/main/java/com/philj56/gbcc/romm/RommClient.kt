package com.philj56.gbcc.romm

import android.os.Build
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

class RommApiException(val code: Int, message: String) : IOException(message)

class RommClient(private val config: RommConfig) {

    private val baseUrl: HttpUrl = RommPrefs.normalizeUrl(config.serverUrl).toHttpUrlOrNull()
        ?: throw IllegalArgumentException("Invalid RomM server URL: ${config.serverUrl}")

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private fun authHeaderValue(): String? {
        return when {
            config.username.isNotBlank() -> Credentials.basic(config.username, config.password)
            config.password.isNotBlank() -> "Bearer ${config.password.trim()}"
            else -> null
        }
    }

    private fun newRequestBuilder(url: HttpUrl): Request.Builder {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "gbcc-romm/1.0")
        authHeaderValue()?.let { builder.header("Authorization", it) }
        return builder
    }

    private fun executeJson(request: Request): String {
        http.newCall(request).execute().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = try {
                    JSONObject(bodyStr).optString("detail", "")
                } catch (_: Exception) {
                    ""
                }
                val msg = if (detail.isNotBlank()) {
                    "HTTP ${response.code}: $detail"
                } else {
                    "HTTP ${response.code}: ${response.message.ifBlank { "Request failed" }}"
                }
                throw RommApiException(response.code, msg)
            }
            return bodyStr
        }
    }

    fun testConnection(): RommConnectionResult {
        var version: String? = null
        try {
            val hbUrl = baseUrl.newBuilder().addPathSegments("api/heartbeat").build()
            val hb = JSONObject(executeJson(newRequestBuilder(hbUrl).get().build()))
            version = hb.optJSONObject("SYSTEM")?.optString("VERSION")?.ifBlank { null }
                ?: hb.optString("version").ifBlank { null }
        } catch (_: Exception) {
            // Heartbeat is optional on some setups
        }

        val meUrl = baseUrl.newBuilder().addPathSegments("api/users/me").build()
        val meBody = executeJson(newRequestBuilder(meUrl).get().build())
        val username = if (meBody.isNotBlank() && meBody.trim() != "null") {
            JSONObject(meBody).optString("username").ifBlank { null }
        } else null

        val platforms = getPlatforms()
        val gbCount = platforms.count { it.isGameBoyFamily() }
        return RommConnectionResult(
            serverVersion = version,
            username = username,
            totalPlatforms = platforms.size,
            gbPlatforms = gbCount
        )
    }

    fun getPlatforms(): List<RommPlatform> {
        val url = baseUrl.newBuilder().addPathSegments("api/platforms").build()
        val arr = JSONArray(executeJson(newRequestBuilder(url).get().build()))
        val out = ArrayList<RommPlatform>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name", "")
            val displayName = o.optString("display_name", "").ifBlank {
                o.optString("custom_name", "").ifBlank { name }
            }
            out.add(
                RommPlatform(
                    id = o.optInt("id"),
                    slug = o.optString("slug", ""),
                    fsSlug = o.optString("fs_slug", ""),
                    name = name,
                    displayName = displayName,
                    romCount = o.optInt("rom_count", 0)
                )
            )
        }
        return out
    }

    fun searchRoms(
        query: String,
        platformIds: List<Int> = emptyList(),
        limit: Int = 50,
        offset: Int = 0,
        orderBy: String = "name",
        orderDir: String = "asc",
        genres: List<String> = emptyList(),
        regions: List<String> = emptyList()
    ): RommRomsPage {
        fun buildRequestUrl(effectiveOrderBy: String, effectiveOrderDir: String): HttpUrl {
            val urlBuilder = baseUrl.newBuilder()
                .addPathSegments("api/roms")
                .addQueryParameter("limit", limit.toString())
                .addQueryParameter("offset", offset.toString())
                .addQueryParameter("order_by", effectiveOrderBy)
                .addQueryParameter("order_dir", effectiveOrderDir)

            if (query.isNotBlank()) {
                urlBuilder.addQueryParameter("search_term", query.trim())
            }
            for (pid in platformIds) {
                urlBuilder.addQueryParameter("platform_ids", pid.toString())
            }
            for (genre in genres) {
                if (genre.isNotBlank()) {
                    urlBuilder.addQueryParameter("genres", genre)
                }
            }
            for (region in regions) {
                if (region.isNotBlank()) {
                    urlBuilder.addQueryParameter("regions", region)
                }
            }
            return urlBuilder.build()
        }

        val body = try {
            executeJson(newRequestBuilder(buildRequestUrl(orderBy, orderDir)).get().build()).trim()
        } catch (e: RommApiException) {
            // Older RomM versions may not support metadata order_by columns; retry with name sort.
            if (e.code == 422 && orderBy != "name") {
                executeJson(newRequestBuilder(buildRequestUrl("name", "asc")).get().build()).trim()
            } else {
                throw e
            }
        }
        return if (body.startsWith("[")) {
            val arr = JSONArray(body)
            val items = parseRomArray(arr)
            RommRomsPage(items = items, total = items.size, limit = limit, offset = offset)
        } else {
            val obj = JSONObject(body)
            val arr = obj.optJSONArray("items") ?: JSONArray()
            RommRomsPage(
                items = parseRomArray(arr),
                total = obj.optInt("total", arr.length()),
                limit = obj.optInt("limit", limit),
                offset = obj.optInt("offset", offset)
            )
        }
    }

    fun getRom(romId: Int): RommRom {
        val url = baseUrl.newBuilder().addPathSegments("api/roms/$romId").build()
        val body = executeJson(newRequestBuilder(url).get().build())
        return parseRom(JSONObject(body))
    }

    fun findRomByHash(md5: String? = null, sha1: String? = null, crc32: String? = null): RommRom? {
        if (md5.isNullOrBlank() && sha1.isNullOrBlank() && crc32.isNullOrBlank()) return null
        val urlBuilder = baseUrl.newBuilder().addPathSegments("api/roms/by-hash")
        if (!md5.isNullOrBlank()) urlBuilder.addQueryParameter("md5_hash", md5)
        if (!sha1.isNullOrBlank()) urlBuilder.addQueryParameter("sha1_hash", sha1)
        if (!crc32.isNullOrBlank()) urlBuilder.addQueryParameter("crc_hash", crc32)
        return try {
            val body = executeJson(newRequestBuilder(urlBuilder.build()).get().build())
            parseRom(JSONObject(body))
        } catch (e: RommApiException) {
            if (e.code == 404) null else throw e
        }
    }

    fun downloadRom(
        rom: RommRom,
        destDir: File,
        onProgress: ((downloaded: Long, total: Long) -> Unit)? = null
    ): File {
        destDir.mkdirs()
        val url = baseUrl.newBuilder()
            .addPathSegments("api/roms/${rom.id}/content")
            .addPathSegment(rom.fsName)
            .build()

        val tempFile = File(destDir, ".romm_dl_${rom.id}_${System.currentTimeMillis()}.tmp")
        try {
            val request = newRequestBuilder(url).header("Accept", "*/*").get().build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw RommApiException(response.code, "Download failed (HTTP ${response.code})")
                }
                val body = response.body ?: throw IOException("Empty download response")
                val totalBytes = body.contentLength().let { if (it > 0) it else rom.fsSizeBytes }
                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var downloaded = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            onProgress?.invoke(downloaded, totalBytes)
                        }
                    }
                }
            }

            if (isSevenZipFile(tempFile) || rom.fsExtension.equals("7z", ignoreCase = true) ||
                rom.fsName.endsWith(".7z", ignoreCase = true)
            ) {
                val extracted = extractRomFromSevenZip(tempFile, destDir)
                tempFile.delete()
                return extracted
            }

            if (isZipFile(tempFile) || rom.fsExtension.equals("zip", ignoreCase = true) ||
                rom.fsName.endsWith(".zip", ignoreCase = true)
            ) {
                val extracted = extractRomFromZip(tempFile, destDir)
                tempFile.delete()
                return extracted
            }

            if (!isSupportedRomFileName(rom.fsName)) {
                val ext = rom.fsExtension.ifBlank { rom.fsName.substringAfterLast('.', "unknown") }
                throw IOException("Only .gb, .gbc, and .gba ROMs are supported (got .$ext)")
            }

            val defaultName = if (isGbaFileName(rom.fsName)) "rom.gba" else "rom.gbc"
            val safeName = sanitizeFileName(rom.fsName, defaultName = defaultName)
            val target = File(destDir, safeName)
            if (target.exists()) target.delete()
            if (!tempFile.renameTo(target)) {
                tempFile.copyTo(target, overwrite = true)
                tempFile.delete()
            }
            return target
        } catch (e: Exception) {
            tempFile.delete()
            throw e
        }
    }

    fun getSaves(romId: Int): List<RommSave> {
        val url = baseUrl.newBuilder()
            .addPathSegments("api/saves")
            .addQueryParameter("rom_id", romId.toString())
            .build()
        val arr = JSONArray(executeJson(newRequestBuilder(url).get().build()))
        val out = ArrayList<RommSave>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optBoolean("missing_from_fs", false)) continue
            out.add(parseSave(o))
        }
        return out.sortedByDescending { parseIsoTimestamp(it.updatedAt.ifBlank { it.createdAt }) }
    }

    fun downloadSave(save: RommSave, destFile: File) {
        destFile.parentFile?.mkdirs()
        val url = baseUrl.newBuilder()
            .addPathSegments("api/saves/${save.id}/content")
            .build()
        val tmp = File(destFile.parentFile, ".${destFile.name}.tmp")
        try {
            val request = newRequestBuilder(url).header("Accept", "*/*").get().build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw RommApiException(response.code, "Save download failed (HTTP ${response.code})")
                }
                val body = response.body ?: throw IOException("Empty save download response")
                body.byteStream().use { input ->
                    FileOutputStream(tmp).use { output ->
                        input.copyTo(output)
                    }
                }
            }
            if (destFile.exists()) {
                val backup = File(destFile.parentFile, "${destFile.name}.bak")
                destFile.copyTo(backup, overwrite = true)
                destFile.delete()
            }
            if (!tmp.renameTo(destFile)) {
                tmp.copyTo(destFile, overwrite = true)
                tmp.delete()
            }
            val ts = parseIsoTimestamp(save.updatedAt.ifBlank { save.createdAt })
            if (ts > 0L) {
                destFile.setLastModified(ts)
            }
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }

        // Best-effort confirmation for RomM 5.x save tracking
        try {
            val confirmUrl = baseUrl.newBuilder()
                .addPathSegments("api/saves/${save.id}/downloaded")
                .build()
            val req = newRequestBuilder(confirmUrl)
                .post("{}".toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(req).execute().close()
        } catch (_: Exception) {
        }
    }

    fun uploadSave(
        romId: Int,
        saveFile: File,
        existingSaveId: Int? = null,
        emulator: String = "gbcc"
    ): RommSave {
        val filePart = saveFile.asRequestBody("application/octet-stream".toMediaType())
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("saveFile", saveFile.name, filePart)
            .build()

        if (existingSaveId != null) {
            val putUrl = baseUrl.newBuilder()
                .addPathSegments("api/saves/$existingSaveId")
                .build()
            try {
                val body = executeJson(newRequestBuilder(putUrl).put(multipart).build())
                return parseSave(JSONObject(body))
            } catch (e: RommApiException) {
                if (e.code != 404 && e.code != 405 && e.code != 422) throw e
            }
        }

        val postUrl = baseUrl.newBuilder()
            .addPathSegments("api/saves")
            .addQueryParameter("rom_id", romId.toString())
            .addQueryParameter("emulator", emulator)
            .addQueryParameter("overwrite", "true")
            .build()
        val body = executeJson(newRequestBuilder(postUrl).post(multipart).build())
        return parseSave(JSONObject(body))
    }

    fun fetchCoverBytes(coverUrl: String): ByteArray? {
        val resolved = resolveCoverUrl(baseUrl, coverUrl) ?: return null
        return try {
            val builder = Request.Builder()
                .url(resolved)
                .header("Accept", "image/*")
                .header("User-Agent", "gbcc-romm/1.0")
            if (isSameOrigin(baseUrl, resolved)) {
                authHeaderValue()?.let { builder.header("Authorization", it) }
            }
            http.newCall(builder.get().build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val contentType = resp.header("Content-Type")?.lowercase(Locale.ROOT).orEmpty()
                if (contentType.startsWith("text/") || contentType.contains("json") || contentType.contains("html")) {
                    return null
                }
                resp.body?.bytes()?.takeIf { it.isNotEmpty() }
            }
        } catch (_: Exception) {
            null
        }
    }

    fun fetchCoverBytes(coverUrls: List<String>): ByteArray? {
        for (url in coverUrls) {
            val bytes = fetchCoverBytes(url)
            if (bytes != null && bytes.isNotEmpty()) {
                return bytes
            }
        }
        return null
    }

    private fun parseRomArray(arr: JSONArray): List<RommRom> {
        val out = ArrayList<RommRom>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(parseRom(o))
        }
        return out
    }

    private fun parseRom(o: JSONObject): RommRom = parseRomJson(o)

    private fun parseSave(o: JSONObject): RommSave {
        return RommSave(
            id = o.optInt("id"),
            romId = o.optInt("rom_id"),
            fileName = o.optString("file_name", ""),
            fileExtension = o.optString("file_extension", ""),
            fileSizeBytes = o.optLong("file_size_bytes", 0L),
            updatedAt = o.optString("updated_at", ""),
            createdAt = o.optString("created_at", ""),
            emulator = o.optString("emulator", "").ifBlank { null },
            slot = o.optString("slot", "").ifBlank { null },
            contentHash = o.optString("content_hash", "").ifBlank { null }
        )
    }

    private fun isSevenZipFile(file: File): Boolean {
        if (file.length() < 6) return false
        val magic = ByteArray(6)
        FileInputStream(file).use { it.read(magic) }
        return magic[0] == 0x37.toByte() &&
            magic[1] == 0x7A.toByte() &&
            magic[2] == 0xBC.toByte() &&
            magic[3] == 0xAF.toByte() &&
            magic[4] == 0x27.toByte() &&
            magic[5] == 0x1C.toByte()
    }

    private fun isZipFile(file: File): Boolean {
        if (file.length() < 4) return false
        val magic = ByteArray(4)
        FileInputStream(file).use { it.read(magic) }
        return magic[0] == 0x50.toByte() && magic[1] == 0x4B.toByte() &&
            (magic[2] == 0x03.toByte() || magic[2] == 0x05.toByte())
    }

    companion object {
        private fun parseStringList(arr: JSONArray?): List<String> {
            if (arr == null) return emptyList()
            val out = LinkedHashSet<String>()
            for (i in 0 until arr.length()) {
                val item = arr.opt(i) ?: continue
                val text = when (item) {
                    is String -> item.trim()
                    is JSONObject -> item.optString("name", "").trim()
                    else -> item.toString().trim()
                }
                if (text.isNotEmpty() && !text.equals("null", ignoreCase = true)) {
                    out.add(text)
                }
            }
            return out.toList()
        }

        private fun optNullableString(o: JSONObject?, key: String): String? {
            if (o == null || !o.has(key) || o.isNull(key)) return null
            return o.optString(key, "").trim().ifBlank { null }
        }

        private fun optNullableLong(o: JSONObject?, key: String): Long? {
            if (o == null || !o.has(key) || o.isNull(key)) return null
            val raw = o.opt(key)
            return when (raw) {
                is Number -> raw.toLong()
                is String -> raw.trim().toLongOrNull()
                else -> null
            }
        }

        private fun optNullableDouble(o: JSONObject?, key: String): Double? {
            if (o == null || !o.has(key) || o.isNull(key)) return null
            val raw = o.opt(key)
            val d = when (raw) {
                is Number -> raw.toDouble()
                is String -> raw.trim().toDoubleOrNull()
                else -> null
            }
            return d?.takeIf { !it.isNaN() && it > 0.0 }
        }

        internal fun isSameOrigin(baseUrl: HttpUrl, target: HttpUrl): Boolean {
            return baseUrl.host.equals(target.host, ignoreCase = true) && baseUrl.port == target.port
        }

        internal fun resolveCoverUrl(baseUrl: HttpUrl, rawCoverUrl: String): HttpUrl? {
            val trimmed = rawCoverUrl.trim()
            if (trimmed.isEmpty()) return null
            if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                return trimmed.toHttpUrlOrNull() ?: trimmed.replace(" ", "%20").toHttpUrlOrNull()
            }
            if (trimmed.startsWith("//")) {
                val withScheme = "${baseUrl.scheme}:$trimmed"
                return withScheme.toHttpUrlOrNull() ?: withScheme.replace(" ", "%20").toHttpUrlOrNull()
            }
            val basePrefix = baseUrl.encodedPath.trimEnd('/')
            val relativeTarget = if (trimmed.startsWith("/")) {
                if (basePrefix.isNotEmpty() && !trimmed.startsWith("$basePrefix/")) {
                    "$basePrefix$trimmed"
                } else {
                    trimmed
                }
            } else {
                trimmed
            }
            return baseUrl.resolve(relativeTarget)
                ?: baseUrl.resolve(relativeTarget.replace(" ", "%20"))
        }

        internal fun parseRomJson(o: JSONObject): RommRom {
            val fsName = o.optString("fs_name", "")
            val fsNameNoExt = o.optString("fs_name_no_ext", "").ifBlank {
                fsName.substringBeforeLast('.')
            }
            val name = optNullableString(o, "name") ?: fsNameNoExt.ifBlank { fsName }
            val pathCoverSmall = optNullableString(o, "path_cover_small")
            val pathCoverLarge = optNullableString(o, "path_cover_large")
            val urlCover = optNullableString(o, "url_cover")
            val smallCover = pathCoverSmall ?: urlCover ?: pathCoverLarge
            val largeCover = pathCoverLarge ?: urlCover ?: smallCover

            val metaObj = o.optJSONObject("metadatum")
            val igdbObj = o.optJSONObject("igdb_metadata")
            val mobyObj = o.optJSONObject("moby_metadata")
            val ssObj = o.optJSONObject("ss_metadata")

            fun firstNonEmptyList(vararg candidates: List<String>): List<String> {
                return candidates.firstOrNull { it.isNotEmpty() } ?: emptyList()
            }

            val genres = firstNonEmptyList(
                parseStringList(metaObj?.optJSONArray("genres")),
                parseStringList(igdbObj?.optJSONArray("genres")),
                parseStringList(mobyObj?.optJSONArray("genres")),
                parseStringList(ssObj?.optJSONArray("genres"))
            )
            val franchises = firstNonEmptyList(
                parseStringList(metaObj?.optJSONArray("franchises")),
                parseStringList(igdbObj?.optJSONArray("franchises")),
                parseStringList(ssObj?.optJSONArray("franchises"))
            )
            val companies = firstNonEmptyList(
                parseStringList(metaObj?.optJSONArray("companies")),
                parseStringList(igdbObj?.optJSONArray("companies")),
                parseStringList(mobyObj?.optJSONArray("companies")),
                parseStringList(ssObj?.optJSONArray("companies"))
            )
            val developers = parseStringList(metaObj?.optJSONArray("developers"))
            val publishers = parseStringList(metaObj?.optJSONArray("publishers"))
            val gameModes = firstNonEmptyList(
                parseStringList(metaObj?.optJSONArray("game_modes")),
                parseStringList(igdbObj?.optJSONArray("game_modes")),
                parseStringList(ssObj?.optJSONArray("game_modes"))
            )
            val ageRatings = firstNonEmptyList(
                parseStringList(metaObj?.optJSONArray("age_ratings")),
                parseStringList(igdbObj?.optJSONArray("age_ratings"))
            )
            val regions = parseStringList(o.optJSONArray("regions"))
            val languages = parseStringList(o.optJSONArray("languages"))
            val revision = optNullableString(o, "revision")
            val summary = optNullableString(o, "summary")
            val releaseDateMs = RommMetadata.normalizeReleaseDateMs(
                optNullableLong(metaObj, "first_release_date")
                    ?: optNullableLong(igdbObj, "first_release_date")
                    ?: optNullableLong(ssObj, "first_release_date")
            )
            val averageRating = optNullableDouble(metaObj, "average_rating")
                ?: optNullableDouble(igdbObj, "total_rating")
                ?: optNullableDouble(mobyObj, "moby_score")
                ?: optNullableDouble(ssObj, "ss_score")

            val metadata = RommMetadata(
                summary = summary,
                genres = genres,
                franchises = franchises,
                companies = companies,
                developers = developers,
                publishers = publishers,
                gameModes = gameModes,
                ageRatings = ageRatings,
                regions = regions,
                languages = languages,
                revision = revision,
                firstReleaseDateMs = releaseDateMs,
                averageRating = averageRating,
                coverUrl = smallCover,
                largeCoverUrl = largeCover,
                remoteCoverUrl = urlCover,
                isIdentified = o.optBoolean("is_identified", false)
            )

            return RommRom(
                id = o.optInt("id"),
                name = name,
                fsName = fsName,
                fsNameNoExt = fsNameNoExt,
                fsExtension = o.optString("fs_extension", ""),
                fsSizeBytes = o.optLong("fs_size_bytes", 0L),
                platformId = o.optInt("platform_id", 0),
                platformSlug = o.optString("platform_slug", o.optString("platform_fs_slug", "")),
                platformDisplayName = optNullableString(o, "platform_display_name")
                    ?: optNullableString(o, "platform_custom_name")
                    ?: o.optString("platform_slug", ""),
                coverUrl = smallCover,
                crcHash = optNullableString(o, "crc_hash"),
                md5Hash = optNullableString(o, "md5_hash"),
                sha1Hash = optNullableString(o, "sha1_hash"),
                largeCoverUrl = largeCover,
                metadata = metadata
            )
        }

        internal fun extractRomFromSevenZip(archiveFile: File, destDir: File): File {

            SevenZFile(archiveFile).use { sevenZ ->
                var entry = sevenZ.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val rawName = entry.name.substringAfterLast('/').substringAfterLast('\\')
                        val baseName = sanitizeFileName(rawName, defaultName = "")
                        if (isSupportedRomFileName(baseName)) {
                            val outFile = File(destDir, baseName)
                            FileOutputStream(outFile).use { out ->
                                val buf = ByteArray(16 * 1024)
                                while (true) {
                                    val read = sevenZ.read(buf)
                                    if (read <= 0) break
                                    out.write(buf, 0, read)
                                }
                            }
                            return outFile
                        }
                    }
                    entry = sevenZ.nextEntry
                }
            }
            throw IOException("7z archive does not contain a .gb, .gbc, or .gba ROM file")
        }

        internal fun extractRomFromZip(zipFile: File, destDir: File): File {
            fun tryExtract(charset: Charset): File? {
                FileInputStream(zipFile).use { fis ->
                    val zis = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N || Build.VERSION.SDK_INT == 0) {
                        ZipInputStream(fis, charset)
                    } else {
                        ZipInputStream(fis)
                    }
                    zis.use { zip ->
                        var entry = zip.nextEntry
                        while (entry != null) {
                            if (!entry.isDirectory) {
                                val rawName = entry.name.substringAfterLast('/').substringAfterLast('\\')
                                val baseName = sanitizeFileName(rawName, defaultName = "")
                                if (isSupportedRomFileName(baseName)) {
                                    val outFile = File(destDir, baseName)
                                    FileOutputStream(outFile).use { out -> zip.copyTo(out) }
                                    return outFile
                                }
                            }
                            entry = zip.nextEntry
                        }
                    }
                }
                return null
            }

            val extracted = try {
                tryExtract(StandardCharsets.UTF_8)
            } catch (_: IllegalArgumentException) {
                tryExtract(Charset.forName("Cp437"))
            }
            return extracted ?: throw IOException("ZIP archive does not contain a .gb, .gbc, or .gba ROM file")
        }

        internal fun sanitizeFileName(name: String, defaultName: String = "rom.gbc"): String {
            return name.replace(Regex("[/\\\\:*?\"<>|]"), "_").trim().ifBlank { defaultName }
        }

        fun parseIsoTimestamp(iso: String?): Long {
            if (iso.isNullOrBlank()) return 0L
            val normalized = iso.trim()
                .replace(Regex("(\\.\\d{3})\\d+"), "$1")
                .replace("Z", "+00:00")
            val patterns = listOf(
                "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
                "yyyy-MM-dd'T'HH:mm:ssXXX",
                "yyyy-MM-dd'T'HH:mm:ss.SSS",
                "yyyy-MM-dd'T'HH:mm:ss"
            )
            for (pattern in patterns) {
                try {
                    val sdf = SimpleDateFormat(pattern, Locale.US)
                    sdf.timeZone = TimeZone.getTimeZone("UTC")
                    val d = sdf.parse(normalized)
                    if (d != null) return d.time
                } catch (_: Exception) {
                }
            }
            return 0L
        }
    }
}
