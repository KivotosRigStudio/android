package io.github.kivotos.studio

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class StudioStatusTextTest {
    private val rows by lazy {
        listOf("src/main/assets","stage/android/app/src/main/assets","android/app/src/main/assets")
            .map{File(it,"native-labels.tsv")}.first{it.isFile}.readLines()
            .filter{it.isNotBlank()}.map{it.split('|')}
    }
    private fun localized(i:Int)=StudioStatusText(rows.associate{it[0] to it[i]})
    @Test fun allDynamicTranslationsKeepExactTypedValues() {
        val parameters=mapOf("{n}" to "283","{total}" to "431","{id}" to "ch0230_EX1_Cutin",
            "{path}" to "/Field/Character/field_player_np0283_nonweapon.prefab")
        fun resolve(s:String)=parameters.entries.fold(s){v,(k,x)->v.replace(k,x)}
        val patterns=rows.filter{'{' in it[0]}
        assertTrue(patterns.size>=24)
        for(i in 0..3) {
            val language=localized(i)
            for(row in patterns){
                assertEquals(4,row.size)
                assertEquals(resolve(row[i]),language.translate(resolve(row[0])))
            }
        }
    }
    @Test fun exactMessagesKeepRegionAndPlaybackDiagnostics() {
        for(i in 1..3) {
            val language=localized(i)
            for(raw in listOf("当前服缺少角色骨架","当前服缺少网格","日服 Unity 依赖目录缺少资源",
                "国服 Unity 依赖目录缺少资源","Unity 演出加载失败","设备无法上传 GLB 贴图",
                "原场景存在非刚体导演轨道","编码器长时间没有响应")) {
                val translated=language.translate(raw)
                assertTrue(raw,!translated.isNullOrBlank() && translated!=raw)
            }
            assertNotEquals(language.translate("日服 Unity 依赖目录缺少资源"),
                language.translate("国服 Unity 依赖目录缺少资源"))
        }
    }
    @Test fun originalNewlinePayloadIsOpaqueEvenWhenItLooksLikeADiagnostic() {
        val en=localized(3)
        assertEquals("2057 bytes\n槽 3.glb",en.translate("2057 字节\n槽 3.glb"))
        assertEquals("ch0172 has no halo",en.translate("ch0172 缺少光环"))
        assertNull(en.translate("ch0172 name 缺少光环"))
        assertNull(en.translate(".\n槽 3"))
    }
    @Test fun notAFreeformTranslatorForPathsScriptTextOrNumbers() {
        val en=localized(3)
        for(s in listOf("","slot-2","Custom_槽 2","槽 2.glb","槽 -1","槽 00000000000","画面_01.glb",
            "H.264 实际帧数 2 / 3.glb","ch0230_EX1_Cutin","缺少预制体 file://not-a-document",
            "缺少预制体 https://invalid.local","缺少预制体 /"+"a".repeat(385),
            "演员 a{n} 不属于当前服，请使用工作台预览","缺少联合片段 ch001 · 旧版"))
            assertNull(s,en.translate(s))
    }
    @Test fun parameterOrderIsLocalAndNoPlaceholderIsInvented() {
        val table=StudioStatusText(mapOf("成员 {n} / {total}" to "{total} members, number {n}",
            "缺少动作 {id}" to "Missing motion {n}","槽 {n}" to "Slot"))
        assertEquals("4 members, number 3",table.translate("成员 3 / 4"))
        assertNull(table.translate("缺少动作 Hina_EX1"))
        assertNull(table.translate("槽 4"))
    }
}
