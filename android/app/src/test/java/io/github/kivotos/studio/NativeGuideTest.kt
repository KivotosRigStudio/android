package io.github.kivotos.studio

import com.google.gson.JsonParser
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class NativeGuideTest {
    private val assets=File("src/main/assets")
    @Test fun everyLocalRouteHasFourLanguageHelp(){
        val data=JsonParser.parseString(File(assets,"guideMessages.json").readText()).asJsonObject
        val ids=mutableSetOf("guidePrevious","guideNext","guideDone")
        val routes=mutableSetOf<String>()
        assertEquals(8,nativeGuidePages.size)
        nativeGuidePages.forEach {page->
            assertTrue(ids.add(page.title));assertTrue(page.steps.size>=2)
            for(item in page.steps){
                assertTrue(ids.add(item.key));assertTrue(ids.add(item.key+"Text"))
                routes+=item.destination
            }
        }
        assertEquals(setOf("资源","A","B","EX","时间轴","咖啡厅","换人","联合","调整","道具","导出"),routes)
        assertEquals(ids,data.keySet())
        for(key in ids){
            val v=data.getAsJsonObject(key)
            assertEquals(setOf("zh","ja","ko","en"),v.keySet())
            v.entrySet().forEach {assertTrue("Empty: $key / ${it.key}",it.value.asString.isNotBlank())}
        }
    }

    @Test fun noObsoleteWebOrProxyActionsRemain(){
        val disallowed=Regex("Cloudflare|[a-z]+://|代理 URL|代理网址|Wiki 在线|连接 Wiki|WebGL|浏览器|下载 GIF|导出并下载|proxy URL",RegexOption.IGNORE_CASE)
        for(name in listOf("messages.json","guideMessages.json","native-labels.tsv")){
            val content=File(assets,name).readText()
            assertNull(disallowed.find(content)?.value)
        }
        val guide=File(assets,"guideMessages.json").readText()
        for(term in listOf("Shizuku","GLB","PNG ZIP","WebM","MP4",".joint.br","咖啡厅"))assertTrue(term,term in guide)
    }
}
