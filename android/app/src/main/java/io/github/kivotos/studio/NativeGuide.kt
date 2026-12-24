package io.github.kivotos.studio

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONObject

internal data class GuideAction(val key:String,val destination:String,val icon:Mark)
internal data class GuidePage(val title:String,val steps:List<GuideAction>)

// Navigation is defined exclusively in code. Text never carries a URI, file,
// permission request, launch action or auto-connect command.
internal val nativeGuidePages=listOf(
    GuidePage("source",listOf(GuideAction("file","A",Mark.CUBE),GuideAction("device","资源",Mark.LIBRARY))),
    GuidePage("casting",listOf(GuideAction("actor","A",Mark.FACE),GuideAction("motion","B",Mark.SWAP))),
    GuidePage("ex",listOf(GuideAction("exPlay","EX",Mark.CLIP),GuideAction("timing","时间轴",Mark.LOOP))),
    GuidePage("cafe",listOf(GuideAction("furniture","咖啡厅",Mark.CUBE),GuideAction("partner","咖啡厅",Mark.SWAP))),
    GuidePage("recast",listOf(GuideAction("story","换人",Mark.FRONT),GuideAction("pickup","换人",Mark.HAND))),
    GuidePage("joint",listOf(GuideAction("slots","联合",Mark.CHAIN),GuideAction("pair","联合",Mark.CLIP))),
    GuidePage("stage",listOf(GuideAction("adjust","调整",Mark.INSPECTOR),GuideAction("attach","道具",Mark.MOVE))),
    GuidePage("export",listOf(GuideAction("trim","时间轴",Mark.CLIP),GuideAction("save","导出",Mark.EXPORT)))
)

/** Native guide, including file-only use. All steps are informational until
 * tapped; a tap opens one local panel only, never a picker or a permission. */
@Composable internal fun StudioHelp(close:()->Unit,guide:String="guideMessages.json",navigate:(String)->Unit){
    val context=LocalContext.current
    val lang=LocalLabels.current.language
    val words=remember(context,guide){context.assets.open(guide).bufferedReader().use {JSONObject(it.readText())}}
    fun msg(key:String)=words.getJSONObject(key).getString(lang)
    var idx by rememberSaveable {mutableIntStateOf(0)}
    val page=nativeGuidePages[idx]
    val colors=MaterialTheme.colorScheme
    val portrait=LocalConfiguration.current.orientation==android.content.res.Configuration.ORIENTATION_PORTRAIT
    StudioModalSheet("使用说明",close,fraction=if(portrait).78f else .94f,wrap=portrait) {
        val tabs=rememberLazyListState()
        LaunchedEffect(idx){
            val layout=tabs.layoutInfo
            if(layout.visibleItemsInfo.none {it.index==idx && it.offset>=0 && it.offset+it.size<=layout.viewportEndOffset})
                tabs.animateScrollToItem(idx)
        }
        LazyRow(state=tabs,contentPadding=PaddingValues(horizontal=12.dp,vertical=7.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            itemsIndexed(nativeGuidePages){i,item->
                Chip(msg(item.title),{idx=i},idx==i,modifier=Modifier.testTag("guide-section-"+item.title))
            }
        }
        key(page.title){
            Column(Modifier.weight(1f,fill=!portrait).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=12.dp,vertical=5.dp),
                verticalArrangement=Arrangement.spacedBy(10.dp)){
                for(step in page.steps){
                    Surface(onClick={navigate(if(guide=="guideMessages.json")step.destination else step.key)},shape=MaterialTheme.shapes.large,
                        modifier=Modifier.fillMaxWidth().testTag("guide-action-"+step.key),
                        color=colors.surface){
                        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(7.dp)){
                            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)){
                                Glyph(step.icon,colors.primary,18.dp)
                                Text(msg(step.key),Modifier.weight(1f),style=MaterialTheme.typography.titleSmall,
                                    color=colors.onSurface,fontWeight=FontWeight.SemiBold)
                                Glyph(Mark.NEXT,colors.primary,14.dp)
                            }
                            Text(msg(step.key+"Text"),style=MaterialTheme.typography.bodyMedium,color=colors.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        HorizontalDivider(thickness=.5.dp,color=colors.outlineVariant)
        Box(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=6.dp)){
            TextButton({if(idx>0)idx--},enabled=idx>0,modifier=Modifier.align(Alignment.CenterStart).testTag("guide-previous")){
                Text(msg("guidePrevious"))
            }
            Text("${idx+1} / ${nativeGuidePages.size}",Modifier.align(Alignment.Center),style=MaterialTheme.typography.labelMedium,color=colors.onSurfaceVariant)
            TextButton({if(idx==nativeGuidePages.lastIndex)close() else idx++},modifier=Modifier.align(Alignment.CenterEnd).testTag("guide-next")){
                Text(msg(if(idx==nativeGuidePages.lastIndex)"guideDone" else "guideNext"))
            }
        }
    }
}
