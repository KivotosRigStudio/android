package io.github.kivotos.studio

import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class UnityOriginalTest {
    @Test fun croppedThreeSecondExportStartsAtTheChosenInPointAndRespectsSpeed() {
        for(kind in OutputKind.entries){
            val grid=SampleGrid(ExportOptions(kind,256,144,30,4.9f,9.4f,1.5f,0))
            assertEquals(90,grid.count)
            assertEquals(4.9f,grid.seconds(0),0f)
            assertEquals(5f,grid.seconds(2),.000001f)
            assertEquals(9.35f,grid.seconds(89),.000001f)
            if(kind==OutputKind.GIF)assertEquals(300,(0 until grid.count).sumOf {grid.delay(it)})
        }
    }

    @Test fun screenExportUsesFullWindowAndKeepsManualLongEdge() {
        val wide=ExportCrop(2400,1080,SCREEN_ASPECT)
        assertEquals(2400 to 1080,wide.pixels(0,OutputKind.MP4))
        assertEquals(720 to 324,wide.pixels(720,OutputKind.GIF))
        val portrait=ExportCrop(1081,2401,SCREEN_ASPECT)
        assertEquals(1081 to 2401,portrait.pixels(0,OutputKind.PNG))
        assertEquals(1080 to 2400,portrait.pixels(0,OutputKind.WEBM))
    }

    @Test fun originalSizeUsesTheViewportCropAndFreeKeepsPortraitAspect() {
        val landscape=ExportCrop(1200,600,"16:9")
        assertEquals(1067 to 600,landscape.pixels(0,OutputKind.PNG))
        assertEquals(1066 to 600,landscape.pixels(0,OutputKind.MP4))
        val viewport=ExportCrop(737,415,"16:9")
        assertEquals(736 to 414,viewport.pixels(0,OutputKind.WEBM))
        assertEquals(737 to 415,viewport.pixels(0,OutputKind.PNG))
        assertEquals(737 to 415,viewport.pixels(0,OutputKind.GIF))
        assertEquals(480 to 270,landscape.pixels(480,OutputKind.GIF))
        assertEquals(240 to 480,ExportCrop(600,1200,"自由").pixels(480,OutputKind.WEBM))
    }

    @Test fun framingBoundsAndTimingMatchExportSampling() {
        val square=ExportCrop(720,1280,"1:1")
        assertEquals(0.0,square.left,0.0)
        assertEquals(280.0,square.top,0.0)
        val wide=ExportCrop(720,1280,"16:9")
        assertEquals(437.5,wide.top,0.0)
        assertEquals(16f/9,wide.zoom,0.0001f)
        val options=ExportOptions(OutputKind.GIF,480,270,60,0.5f,1.25f,1.5f,0)
        val gif=SampleGrid(options)
        assertEquals(25,gif.count)
        assertEquals(50.0,gif.effectiveFps,0.0)
        val mp4=SampleGrid(options.copy(kind=OutputKind.MP4))
        assertEquals(30,mp4.count)
        assertEquals(0.5f,mp4.seconds(0),0f)
        val start=1530*.001f
        val trim=options.copy(kind=OutputKind.PNG,fps=30,start=start,end=start+.5f,speed=1f)
        assertEquals(15,SampleGrid(trim).count)
        assertEquals(16,SampleGrid(trim.copy(end=start+.501f)).count)
    }

    @Test fun chinaActorsAndCrossRigAttack() {
        val path = System.getenv("KIVOTOS_CN_FIXTURES")
        assumeTrue(path != null)
        val files = File(path!!).listFiles()!!
        val mesh = files.first {it.name.contains("-aru_original-_mxdependency-meshes-")}
        val full = UnityArchive(mesh.name,mesh.readBytes())
        assertEquals(full.assets.map {it.name.lowercase()},mesh.inputStream().use {bundleAssets(mesh.name,it)})
        fun actor(key: String): NativeActor {
            val selected = files.filter { it.name.contains("-${key}-") &&
                listOf("meshes","textures","materials","animationclips").any { kind -> it.name.contains("dependency-$kind-") } }
            val sharedFace = files.filter { it.name.contains("-characters-_mxcommon-") }
            return ActorReader(UnityLibrary(selected + sharedFace)).load(key)
        }
        val a = actor("aru_original")
        val b = actor("haruna_original")
        assertEquals(listOf(90,4),a.meshes.map { it.bones.size }.filter { it > 0 })
        assertEquals(listOf(109,1,1,3),b.meshes.map { it.bones.size }.filter { it > 0 })
        for ((actor,driver) in listOf(a to b,b to a)) {
            for (suffix in listOf("normal_idle","normal_attack_ing","cafe_walk","victory_start")) {
                val clip = driver.clips.values.single { it.name.equals(driver.key+"_"+suffix,true) }
                val animation = RigAnimation(driver,clip)
                if (driver === b && suffix == "normal_attack_ing") assertEquals(1.4f,animation.duration,0.0001f)
                val playback = RigPlayback(actor,driver,animation)
                val first = playback.pose(0f)
                val second = playback.pose(animation.duration * 0.4f)
                assertTrue(first.indices.count { i -> first[i].rotation.indices.any {
                    kotlin.math.abs(first[i].rotation[it]-second[i].rotation[it]) > 0.0001f } } > 10)
            }
        }
    }
    @Test fun japaneseCatalogIncludesBothPatchLists() {
        val path = System.getenv("KIVOTOS_JP_PACKING_LIST")
        assumeTrue(path != null)
        val list = japanesePackingList(File(path!!).readBytes())
        val expected=mapOf("r98-17" to 27857,"r98-25" to 27903).getValue(list.revision)
        assertEquals(expected,list.entries.size)
        assertTrue(list.entries.any { it.key.contains("-aru_original-") && it.value == 3621406L })
    }
}
