package com.philj56.gbcc.romm

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RommMetadataTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parseRomJsonExtractsRomm5Metadata() {
        val json = JSONObject(
            """
            {
              "id": 42,
              "name": "Pokémon Sapphire Version",
              "fs_name": "Pokemon - Sapphire Version (USA, Europe) (Rev 2).gba",
              "fs_name_no_ext": "Pokemon - Sapphire Version (USA, Europe) (Rev 2)",
              "fs_extension": "gba",
              "fs_size_bytes": 16777216,
              "platform_id": 7,
              "platform_slug": "gba",
              "platform_display_name": "Game Boy Advance",
              "path_cover_small": "/assets/romm/resources/roms/7/42/cover/small.png",
              "path_cover_large": "/assets/romm/resources/roms/7/42/cover/big.png",
              "summary": "Explore the Hoenn region and stop Team Aqua.",
              "regions": ["USA", "Europe"],
              "languages": ["en"],
              "revision": "Rev 2",
              "is_identified": true,
              "metadatum": {
                "rom_id": 42,
                "genres": ["Role-playing (RPG)", "Adventure"],
                "franchises": ["Pokémon"],
                "companies": ["Game Freak", "Nintendo"],
                "developers": ["Game Freak"],
                "publishers": ["Nintendo"],
                "game_modes": ["Single player", "Multiplayer"],
                "age_ratings": ["ESRB: E"],
                "first_release_date": 1037836800000,
                "average_rating": 86.7
              }
            }
            """.trimIndent()
        )

        val rom = RommClient.parseRomJson(json)
        assertEquals(42, rom.id)
        assertEquals("Pokémon Sapphire Version", rom.name)
        assertEquals("/assets/romm/resources/roms/7/42/cover/small.png", rom.coverUrl)
        assertEquals("/assets/romm/resources/roms/7/42/cover/big.png", rom.largeCoverUrl)

        val meta = rom.metadata
        assertTrue(meta.isIdentified)
        assertTrue(meta.hasAnyMetadata)
        assertEquals("Explore the Hoenn region and stop Team Aqua.", meta.summary)
        assertEquals(listOf("Role-playing (RPG)", "Adventure"), meta.genres)
        assertEquals(listOf("Pokémon"), meta.franchises)
        assertEquals(listOf("Game Freak"), meta.developers)
        assertEquals(listOf("Nintendo"), meta.publishers)
        assertEquals(listOf("USA", "Europe"), meta.regions)
        assertEquals(listOf("en"), meta.languages)
        assertEquals("Rev 2", meta.revision)
        assertEquals(2002, meta.releaseYear)
        assertEquals("Game Freak", meta.primaryCompany)
        assertEquals("87/100", meta.formattedRating)
        assertEquals("★ 87", meta.shortRating)
        assertEquals(
            "Game Boy Advance • 2002 • Role-playing (RPG) • ★ 87",
            meta.compactSubtitle(rom.platformDisplayName)
        )
    }

    @Test
    fun parseRomJsonHandlesLegacySecondsTimestampAndObjectLists() {
        val json = JSONObject(
            """
            {
              "id": 99,
              "name": "Metroid Fusion",
              "fs_name": "Metroid Fusion (USA).gba",
              "fs_extension": "gba",
              "fs_size_bytes": 8388608,
              "platform_id": 7,
              "platform_slug": "gba",
              "regions": ["USA"],
              "igdb_metadata": {
                "genres": [{"id": 1, "name": "Platform"}, {"id": 2, "name": "Adventure"}],
                "companies": ["Nintendo R&D1"],
                "first_release_date": 1037577600,
                "total_rating": 91.2
              }
            }
            """.trimIndent()
        )

        val rom = RommClient.parseRomJson(json)
        assertEquals(2002, rom.metadata.releaseYear)
        assertEquals(listOf("Platform", "Adventure"), rom.metadata.genres)
        assertEquals(listOf("Nintendo R&D1"), rom.metadata.companies)
        assertEquals("★ 91", rom.metadata.shortRating)
        assertEquals("GBA • 2002 • Platform • ★ 91", rom.metadata.compactSubtitle("GBA"))
    }

    @Test
    fun localSearchMatchesFilenameTitleAndMetadataTokens() {
        val mapping = RommMapping(
            localFileName = "pkmn_sapphire.gba",
            romId = 42,
            romName = "Pokémon Sapphire Version",
            platformSlug = "gba",
            platformDisplayName = "Game Boy Advance",
            fsName = "Pokemon - Sapphire Version (USA).gba",
            metadata = RommMetadata(
                summary = "Explore the Hoenn region.",
                genres = listOf("Role-playing (RPG)"),
                developers = listOf("Game Freak"),
                publishers = listOf("Nintendo"),
                franchises = listOf("Pokémon"),
                regions = listOf("USA"),
                firstReleaseDateMs = 1037836800000L,
                averageRating = 86.7
            )
        )

        assertTrue(mapping.matchesLocalSearch("sapphire"))
        assertTrue(mapping.matchesLocalSearch("rpg 2002"))
        assertTrue(mapping.matchesLocalSearch("game freak hoenn"))
        assertTrue(mapping.matchesLocalSearch("nintendo usa"))
        assertFalse(mapping.matchesLocalSearch("racing 1995"))
    }

    @Test
    fun mappingStorePersistsMetadataAndReadsLegacyFormat() {
        val storeFile = File(tempFolder.root, "romm_mappings.json")

        // Write legacy v0.2.0 format without metadata/cover fields
        storeFile.writeText(
            """
            [
              {
                "localFileName": "Tetris.gb",
                "romId": 5,
                "romName": "Tetris",
                "platformSlug": "gb",
                "fsName": "Tetris (World).gb",
                "lastSyncedAtMs": 12345
              }
            ]
            """.trimIndent()
        )

        val store = RommMappingStore(storeFile)
        val legacy = store.getByLocalFile("Tetris.gb")
        assertNotNull(legacy)
        assertNull(legacy?.metadata)
        assertNull(legacy?.coverFileName)
        assertEquals(5, legacy?.romId)

        // Save enriched mapping with full metadata & cover
        val meta = RommMetadata(
            summary = "Classic falling blocks puzzle game.",
            genres = listOf("Puzzle"),
            developers = listOf("Bullet-Proof Software"),
            regions = listOf("World"),
            firstReleaseDateMs = 613872000000L,
            averageRating = 88.0,
            coverUrl = "/assets/cover/5.png",
            isIdentified = true
        )
        store.put(
            legacy!!.copy(
                platformDisplayName = "Game Boy",
                metadata = meta,
                coverFileName = "rom_5.img",
                metadataUpdatedAtMs = 999999L
            )
        )

        val reloaded = RommMappingStore(storeFile).getByLocalFile("tetris.gb")
        assertNotNull(reloaded)
        assertEquals("Game Boy", reloaded?.platformDisplayName)
        assertEquals("rom_5.img", reloaded?.coverFileName)
        assertEquals(999999L, reloaded?.metadataUpdatedAtMs)
        assertEquals(listOf("Puzzle"), reloaded?.metadata?.genres)
        assertEquals(1989, reloaded?.metadata?.releaseYear)
        assertEquals("Classic falling blocks puzzle game.", reloaded?.metadata?.summary)

        // Rename preserves metadata and cover link
        store.renameLocalFile("Tetris.gb", "Tetris Classic.gb")
        val renamed = store.getByLocalFile("Tetris Classic.gb")
        assertNotNull(renamed)
        assertEquals("rom_5.img", renamed?.coverFileName)
        assertEquals(listOf("Puzzle"), renamed?.metadata?.genres)
    }

    @Test
    fun resolveCoverUrlPreservesQueryParamsAndHandlesSubpathsAndExternalHosts() {
        val rootBase = okhttp3.HttpUrl.Builder()
            .scheme("https")
            .host("romm.example.com")
            .build()

        // RomM path_cover_small includes ?ts=<updated_at> with spaces
        val withTs = RommClient.resolveCoverUrl(
            rootBase,
            "/assets/romm/resources/roms/4/123/cover/small.png?ts=2025-05-01 12:34:56"
        )
        assertNotNull(withTs)
        assertEquals("/assets/romm/resources/roms/4/123/cover/small.png", withTs!!.encodedPath)
        assertEquals("2025-05-01 12:34:56", withTs.queryParameter("ts"))
        assertTrue(RommClient.isSameOrigin(rootBase, withTs))

        // Subpath reverse proxy keeps base prefix when cover path doesn't include it
        val subpathBase = okhttp3.HttpUrl.Builder()
            .scheme("https")
            .host("example.com")
            .addPathSegment("romm")
            .build()
        val underSubpath = RommClient.resolveCoverUrl(
            subpathBase,
            "/assets/romm/resources/roms/4/123/cover/small.png?ts=42"
        )
        assertNotNull(underSubpath)
        assertEquals("/romm/assets/romm/resources/roms/4/123/cover/small.png", underSubpath!!.encodedPath)
        assertEquals("42", underSubpath.queryParameter("ts"))

        // Protocol-relative IGDB URL resolves to external host and does NOT share RomM origin
        val protoRelative = RommClient.resolveCoverUrl(
            rootBase,
            "//images.igdb.com/igdb/image/upload/t_cover_big/co1234.jpg"
        )
        assertNotNull(protoRelative)
        assertEquals("https://images.igdb.com/igdb/image/upload/t_cover_big/co1234.jpg", protoRelative.toString())
        assertFalse(RommClient.isSameOrigin(rootBase, protoRelative!!))

        // Full HTTPS external URL
        val external = RommClient.resolveCoverUrl(
            rootBase,
            "https://images.igdb.com/igdb/image/upload/t_cover_small/co999.jpg"
        )
        assertNotNull(external)
        assertEquals("https://images.igdb.com/igdb/image/upload/t_cover_small/co999.jpg", external.toString())
        assertFalse(RommClient.isSameOrigin(rootBase, external!!))
    }

    @Test
    fun coverCandidatesPreserveFallbackOrder() {
        val json = JSONObject(
            """
            {
              "id": 99,
              "name": "Alien 3",
              "fs_name": "Alien 3 (USA).gb",
              "fs_extension": "gb",
              "fs_size_bytes": 62464,
              "platform_id": 1,
              "platform_slug": "gb",
              "path_cover_small": "/assets/romm/resources/roms/1/99/cover/small.png?ts=2025-01-01",
              "path_cover_large": "/assets/romm/resources/roms/1/99/cover/big.png?ts=2025-01-01",
              "url_cover": "https://images.igdb.com/igdb/image/upload/t_cover_big/co_alien3.jpg"
            }
            """.trimIndent()
        )
        val rom = RommClient.parseRomJson(json)
        assertEquals(
            listOf(
                "/assets/romm/resources/roms/1/99/cover/small.png?ts=2025-01-01",
                "https://images.igdb.com/igdb/image/upload/t_cover_big/co_alien3.jpg",
                "/assets/romm/resources/roms/1/99/cover/big.png?ts=2025-01-01"
            ),
            rom.coverCandidates(preferLarge = false)
        )
        assertEquals(
            listOf(
                "/assets/romm/resources/roms/1/99/cover/big.png?ts=2025-01-01",
                "https://images.igdb.com/igdb/image/upload/t_cover_big/co_alien3.jpg",
                "/assets/romm/resources/roms/1/99/cover/small.png?ts=2025-01-01"
            ),
            rom.coverCandidates(preferLarge = true)
        )
    }
}
