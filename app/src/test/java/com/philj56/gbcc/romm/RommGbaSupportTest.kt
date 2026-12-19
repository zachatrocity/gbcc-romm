package com.philj56.gbcc.romm

import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RommGbaSupportTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private fun platform(
        slug: String = "",
        fsSlug: String = "",
        name: String = "",
        displayName: String = ""
    ) = RommPlatform(
        id = 1,
        slug = slug,
        fsSlug = fsSlug,
        name = name,
        displayName = displayName,
        romCount = 10
    )

    private fun createZip(zipFile: File, entries: Map<String, ByteArray>) {
        ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
            for ((entryName, bytes) in entries) {
                zos.putNextEntry(ZipEntry(entryName))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
    }

    private fun createSevenZ(archiveFile: File, entries: Map<String, ByteArray>) {
        SevenZOutputFile(archiveFile).use { out ->
            for ((entryName, bytes) in entries) {
                val src = tempFolder.newFile()
                src.writeBytes(bytes)
                val entry = out.createArchiveEntry(src, entryName)
                out.putArchiveEntry(entry)
                out.write(bytes)
                out.closeArchiveEntry()
            }
        }
    }

    @Test
    fun platformClassification_gbFamilyAndGba() {
        val gb = platform(slug = "gb", displayName = "Game Boy")
        val gbc = platform(slug = "gbc", displayName = "Game Boy Color")
        val sgb = platform(slug = "sgb", displayName = "Super Game Boy")
        val gba = platform(slug = "gba", displayName = "GBA")
        val gbaSlug = platform(slug = "game-boy-advance", displayName = "Handheld")
        val gbaDisplay = platform(slug = "custom-handheld", displayName = "Game Boy Advance")
        val gbaSp = platform(fsSlug = "gba-sp", name = "SP")

        assertTrue(gb.isGameBoyFamily())
        assertFalse(gb.isGba())

        assertTrue(gbc.isGameBoyFamily())
        assertFalse(gbc.isGba())

        assertTrue(sgb.isGameBoyFamily())
        assertFalse(sgb.isGba())

        for (p in listOf(gba, gbaSlug, gbaDisplay, gbaSp)) {
            assertTrue("Expected isGameBoyFamily() for $p", p.isGameBoyFamily())
            assertTrue("Expected isGba() for $p", p.isGba())
        }

        val snes = platform(slug = "snes", displayName = "Super Nintendo")
        val nds = platform(slug = "nds", displayName = "Nintendo DS")
        val psx = platform(slug = "psx", displayName = "PlayStation")
        for (p in listOf(snes, nds, psx)) {
            assertFalse("Expected !isGameBoyFamily() for $p", p.isGameBoyFamily())
            assertFalse("Expected !isGba() for $p", p.isGba())
        }
    }

    @Test
    fun romFileNameHelpers_matchGbGbcGba() {
        assertTrue(isSupportedRomFileName("Tetris.gb"))
        assertTrue(isSupportedRomFileName("Pokemon Crystal.gbc"))
        assertTrue(isSupportedRomFileName("Metroid Fusion.gba"))
        assertTrue(isSupportedRomFileName("GOLDEN_SUN.GBA"))
        assertFalse(isSupportedRomFileName("MarioKart.nds"))
        assertFalse(isSupportedRomFileName("readme.txt"))
        assertFalse(isSupportedRomFileName("archive.gba.zip"))

        assertTrue(isGbaFileName("Metroid Fusion.gba"))
        assertTrue(isGbaFileName("GOLDEN_SUN.GBA"))
        assertFalse(isGbaFileName("Pokemon Crystal.gbc"))
        assertFalse(isGbaFileName("Tetris.gb"))
    }

    @Test
    fun extractRomFromZip_extractsGbaAndGbcAndRejectsUnsupported() {
        val destDir = tempFolder.newFolder("zip_out")

        val gbaBytes = byteArrayOf(0x2E, 0x00, 0x00, 0xEA.toByte(), 0x24, 0xFF.toByte())
        val gbaZip = tempFolder.newFile("fusion.zip")
        createZip(
            gbaZip,
            linkedMapOf(
                "README.txt" to "ignore me".toByteArray(),
                "roms/Metroid Fusion.gba" to gbaBytes
            )
        )
        val extractedGba = RommClient.extractRomFromZip(gbaZip, destDir)
        assertEquals("Metroid Fusion.gba", extractedGba.name)
        assertArrayEquals(gbaBytes, extractedGba.readBytes())

        val gbcBytes = byteArrayOf(0x00, 0xC3.toByte(), 0x50, 0x01)
        val gbcZip = tempFolder.newFile("zelda.zip")
        createZip(gbcZip, linkedMapOf("Oracle.gbc" to gbcBytes))
        val extractedGbc = RommClient.extractRomFromZip(gbcZip, destDir)
        assertEquals("Oracle.gbc", extractedGbc.name)
        assertArrayEquals(gbcBytes, extractedGbc.readBytes())

        val badZip = tempFolder.newFile("unsupported.zip")
        createZip(
            badZip,
            linkedMapOf(
                "notes.txt" to "hello".toByteArray(),
                "game.nds" to byteArrayOf(1, 2, 3, 4)
            )
        )
        try {
            RommClient.extractRomFromZip(badZip, destDir)
            fail("Expected IOException for zip without .gb/.gbc/.gba")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains(".gba"))
        }
    }

    @Test
    fun extractRomFromSevenZip_extractsGbaAndRejectsUnsupported() {
        val destDir = tempFolder.newFolder("7z_out")
        val gbaBytes = ByteArray(1024) { (it and 0xFF).toByte() }
        val archive = tempFolder.newFile("advance.7z")
        createSevenZ(
            archive,
            linkedMapOf(
                "info.txt" to "readme".toByteArray(),
                "folder/Advance Wars.gba" to gbaBytes
            )
        )

        val extracted = RommClient.extractRomFromSevenZip(archive, destDir)
        assertEquals("Advance Wars.gba", extracted.name)
        assertArrayEquals(gbaBytes, extracted.readBytes())

        val badArchive = tempFolder.newFile("bad.7z")
        createSevenZ(
            badArchive,
            linkedMapOf(
                "info.txt" to "readme".toByteArray(),
                "game.nds" to byteArrayOf(9, 8, 7)
            )
        )
        try {
            RommClient.extractRomFromSevenZip(badArchive, destDir)
            fail("Expected IOException for 7z without .gb/.gbc/.gba")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains(".gba"))
        }
    }

    @Test
    fun isBlankGbaSave_detectsEmptyAllFfAndRtcFooter() {
        val emptyFile = tempFolder.newFile("empty.sav")
        assertTrue(RommSaveSyncManager.isBlankGbaSave(emptyFile))

        val blank128k = tempFolder.newFile("blank128k.sav")
        blank128k.writeBytes(ByteArray(128 * 1024) { 0xFF.toByte() })
        assertTrue(RommSaveSyncManager.isBlankGbaSave(blank128k))

        val blankWithRtc = tempFolder.newFile("blank_rtc.sav")
        val withRtcBytes = ByteArray(128 * 1024 + 16) { 0xFF.toByte() }
        for (i in 0 until 16) {
            withRtcBytes[128 * 1024 + i] = i.toByte()
        }
        blankWithRtc.writeBytes(withRtcBytes)
        assertEquals(131088L, blankWithRtc.length())
        assertTrue(RommSaveSyncManager.isBlankGbaSave(blankWithRtc))

        val nonBlankZero = tempFolder.newFile("nonblank_zero.sav")
        val zeroModified = ByteArray(128 * 1024) { 0xFF.toByte() }
        zeroModified[zeroModified.lastIndex] = 0x00
        nonBlankZero.writeBytes(zeroModified)
        assertFalse(RommSaveSyncManager.isBlankGbaSave(nonBlankZero))

        val nonBlankWithRtc = tempFolder.newFile("nonblank_rtc.sav")
        val realChipWithRtc = ByteArray(128 * 1024 + 16) { 0xFF.toByte() }
        realChipWithRtc[4096] = 0x42
        for (i in 0 until 16) {
            realChipWithRtc[128 * 1024 + i] = (i + 1).toByte()
        }
        nonBlankWithRtc.writeBytes(realChipWithRtc)
        assertFalse(RommSaveSyncManager.isBlankGbaSave(nonBlankWithRtc))

        val smallRealSave = tempFolder.newFile("small.sav")
        smallRealSave.writeBytes("GBA_SAVE_DATA_01".toByteArray())
        assertFalse(RommSaveSyncManager.isBlankGbaSave(smallRealSave))
    }

    @Test
    fun buildLocalSaveInfo_treatsBlankGbaSaveAsNonExistent() {
        val gbaRom = File(tempFolder.root, "Pokemon Emerald.gba")
        val gbcRom = File(tempFolder.root, "Pokemon Crystal.gbc")

        val missingSav = File(tempFolder.root, "missing.sav")
        val missingInfo = RommSaveSyncManager.buildLocalSaveInfo(gbaRom, missingSav)
        assertEquals(missingSav, missingInfo.file)
        assertFalse(missingInfo.exists)
        assertEquals(0L, missingInfo.sizeBytes)
        assertEquals(0L, missingInfo.lastModifiedMs)
        assertNull(missingInfo.sha256)
        assertNull(missingInfo.md5)

        val blankGbaSav = tempFolder.newFile("Pokemon Emerald.sav")
        blankGbaSav.writeBytes(ByteArray(128 * 1024) { 0xFF.toByte() })
        val blankInfo = RommSaveSyncManager.buildLocalSaveInfo(gbaRom, blankGbaSav)
        assertEquals(blankGbaSav, blankInfo.file)
        assertFalse(blankInfo.exists)
        assertEquals(0L, blankInfo.sizeBytes)
        assertEquals(0L, blankInfo.lastModifiedMs)
        assertNull(blankInfo.sha256)
        assertNull(blankInfo.md5)

        val blankGbaRtcSav = tempFolder.newFile("Pokemon Emerald RTC.sav")
        val rtcBytes = ByteArray(128 * 1024 + 16) { 0xFF.toByte() }
        for (i in 0 until 16) {
            rtcBytes[128 * 1024 + i] = (i + 1).toByte()
        }
        blankGbaRtcSav.writeBytes(rtcBytes)
        val blankRtcInfo = RommSaveSyncManager.buildLocalSaveInfo(gbaRom, blankGbaRtcSav)
        assertFalse(blankRtcInfo.exists)
        assertNull(blankRtcInfo.sha256)
        assertNull(blankRtcInfo.md5)

        val gbcAllFfInfo = RommSaveSyncManager.buildLocalSaveInfo(gbcRom, blankGbaSav)
        assertTrue(gbcAllFfInfo.exists)
        assertEquals(blankGbaSav.length(), gbcAllFfInfo.sizeBytes)
        assertNotNull(gbcAllFfInfo.sha256)
        assertNotNull(gbcAllFfInfo.md5)

        val realGbaSav = tempFolder.newFile("real_gba.sav")
        realGbaSav.writeBytes("REAL_GBA_SAVE".toByteArray())
        val realInfo = RommSaveSyncManager.buildLocalSaveInfo(gbaRom, realGbaSav)
        assertTrue(realInfo.exists)
        assertEquals(realGbaSav.length(), realInfo.sizeBytes)
        assertNotNull(realInfo.sha256)
        assertNotNull(realInfo.md5)
    }

    @Test
    fun computeMd5AndCrc32_matchesIndividualHelpers() {
        val sample = tempFolder.newFile("sample.gba")
        // Larger than 16 KiB buffer to exercise multi-chunk streaming
        val payload = ByteArray(40 * 1024 + 137) { ((it * 31 + 7) and 0xFF).toByte() }
        sample.writeBytes(payload)

        val expectedMd5 = RommSaveSyncManager.computeHash(sample, "MD5")
        val expectedCrc = RommSaveSyncManager.computeCrc32(sample)
        val (actualMd5, actualCrc) = RommSaveSyncManager.computeMd5AndCrc32(sample)

        assertEquals(expectedMd5, actualMd5)
        assertEquals(expectedCrc, actualCrc)
        assertEquals(32, actualMd5.length)
        assertEquals(8, actualCrc.length)
    }
}
