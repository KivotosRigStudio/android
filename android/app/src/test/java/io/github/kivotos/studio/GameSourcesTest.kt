package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class GameSourcesTest {
    private val jp = GameRegion.JAPAN
    private val cn = GameRegion.CHINA
    private val sample = AdbFile("same.bundle", 128, false)

    @Test fun localExIncludesSplitAndPrologueDirectorsButKeepsChildTracksInsideTheirCut() {
        val files=listOf(
            "character-ch0230-_mxload-timelines-", "ch0230_ex1_cutin_piano-_mxload-timelines-",
            "character-ch0258_01-_mxload-prefabs-", "ch0258_01_ex1_cutin-_mxload-timelines-",
            "ch0258_01_ex1_cutin_droid-_mxload-timelines-", "assets-_mx-characters-ch0258-_mxdependency-animationclips-",
            "character-yuuka_original-_mxload-prefabs-", "prologdepengroup-assets-_mx-characters-yuuka_original-_mxprolog-",
            "prologgroup-assets-_mx-addressableasset-character-yuuka_original-_mxprolog-",
            "character-ch0263-_mxload-prefabs-", "ch0263_cutin1-_mxload-timelines-", "ch0263_cutin2-_mxload-timelines-"
        ).map {GameBundle(cn,it+"1.bundle",128)}
        val catalog=GameCatalog(cn,files)
        assertEquals(listOf("ch0230","ch0258_01","ch0263","yuuka_original"),catalog.localDirectorKeys())
        assertTrue(files[5] in localDirectorBundles(catalog,"ch0258_01"))
        assertTrue(localDirectorBundles(catalog,"yuuka_original").containsAll(files.subList(6,9)))
        fun main(name:String)=DirectorAsset(name,emptyList(),"/Character/Timeline/$name.playable").isMainCut()
        assertTrue(main("CH0263_Cutin2"))
        assertTrue(main("ReiZyo_Original_New_Ex1_Cutin"))
        assertFalse(main("CH0258_01_Ex1_Cutin_Droid"))
        assertFalse(main("CH0230_Ex1_Cutin_Piano"))
    }

    @Test fun adbPackageListRecognizesExactIdsAndTheirVersions() {
        val output = "package:${cn.packageId} versionCode:73\r\n" +
            "package:${jp.packageId}.other versionCode:1\r\n" +
            "package:${jp.packageId} versionCode:479435\r\nOK\r\n"
        assertEquals(mapOf(jp to "479435", cn to "73"), parseGamePackages(output.lineSequence()))
        assertTrue(parseGamePackages(sequence { yield("OK"); error("read past query result") }).isEmpty())
        assertThrows(IOException::class.java) { parseGamePackages(sequenceOf("cmd: service not found")) }
        assertThrows(IOException::class.java) { parseGamePackages(sequenceOf("package:${cn.packageId} versionCode:73")) }
    }

    @Test fun allFourInstallCombinationsAutomaticallySelectTheFirstReadableGame() {
        for (mask in 0..3) {
            val present = GameRegion.entries.filterIndexed { i, _ -> mask and (1 shl i) != 0 }
            val expected = present.firstOrNull()
            val probes = mutableListOf<String>()
            val result = scanGameSources(
                present.associateWith { "123" },
                { id, folder ->
                    val region = present.single { it.packageId == id }
                    assertEquals(region.bundleDirectory, folder)
                    probes += id
                    listOf(sample)
                },
                { id, path -> path == present.single { it.packageId == id }.bundleDirectory + "/same.bundle" },
            )
            assertEquals(present.toSet(), result.installed)
            assertEquals(expected, result.catalog?.region)
            assertEquals(listOfNotNull(expected?.packageId), probes)
            assertEquals(expected, result.catalog?.bundles?.single()?.region)
            if (expected != null) assertEquals("123", result.catalog?.version)
        }
    }

    @Test fun installedJapanWithNoUsableBundlesFallsBackToChina() {
        val listings = listOf(emptyList(), listOf(AdbFile("empty.bundle", 0, false)), listOf(sample))
        for (jpFiles in listings) {
            val result = scanGameSources(mapOf(cn to "73", jp to "479435"), { id, _ ->
                if (id == jp.packageId) jpFiles else listOf(sample)
            }, { id, _ -> id != jp.packageId })
            assertEquals(cn, result.catalog?.region)
            assertTrue(result.unavailable.any { it.contains("日服") })
            assertEquals("AssetBundles/same.bundle", result.catalog?.bundles?.single()?.gamePath)
        }
    }

    @Test fun explicitRegionNeverReadsTheOtherGame() {
        for (readable in listOf(false, true)) {
            val result = scanGameSources(mapOf(jp to "1", cn to "2"), { id, _ ->
                assertEquals(cn.packageId, id)
                listOf(sample)
            }, { _, _ -> readable }, selected = cn)
            assertEquals(if (readable) cn else null, result.catalog?.region)
        }
    }

    @Test fun sharedGeometryRequiresTheSelectedVariantsOwnPrefab() {
        val shared = GameBundle(jp, "assets-_mx-characters-ch0258-_mxdependency-meshes-1.bundle", 100)
        val one = GameBundle(jp, "character-ch0258_01-_mxload-prefabs-1.bundle", 100)
        val two = GameBundle(jp, "character-ch0258_02-_mxload-prefabs-1.bundle", 100, available = false)
        val catalog = GameCatalog(jp, listOf(shared, one, two))
        assertTrue(catalog.hasModel("ch0258_01"))
        assertFalse(catalog.hasModel("ch0258_02"))
        assertFalse(catalog.hasModel("ch0258_01_enemy"))
    }

    @Test fun aValidNestedBundleMakesJapanEligibleEvenIfTheFirstProbeFails() {
        val result = scanGameSources(mapOf(jp to "479435"), { id, path ->
            assertEquals(jp.packageId, id)
            when (path) {
                "AssetBundles" -> listOf(AdbFile("bad.bundle", 5, false), AdbFile("packed", 0, true),
                    AdbFile("Catalog", 0, true), AdbFile("notes.txt", 5, false))
                "AssetBundles/packed" -> listOf(sample)
                else -> error("unexpected directory $path")
            }
        }, { _, path -> path == "AssetBundles/packed/same.bundle" })
        val catalog = requireNotNull(result.catalog)
        assertEquals(jp, catalog.region)
        assertEquals(listOf("bad.bundle", "packed/same.bundle"), catalog.bundles.map { it.path })
    }

    @Test fun aBrokenAdbConnectionIsReportedInsteadOfSwitchingRegions() {
        assertThrows(IOException::class.java) {
            scanGameSources(mapOf(jp to "479435"), { _, _ -> throw IOException("connection closed") }, { _, _ -> true })
        }
    }
}
