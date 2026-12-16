package io.github.kivotos.studio

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** User-visible state is per installation; a new row on the inactive server
 * never silently changes the selected server or destroys the current scene. */
@Composable internal fun ModelRefreshSettings(studio:ResourceModel){
    val update=studio.updates
    val labels=LocalLabels.current
    Glass(Modifier.fillMaxWidth()){
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            StudioSwitchRow("打开时检查新增模型",update.enabled,update::toggle)
            Label("仅在 Shizuku 已授权且运行时检查本机两服，不下载资源。",
                style=MaterialTheme.typography.bodySmall)
            if(update.enabled){
                if(update.checking)Label("正在检查本机模型…",style=MaterialTheme.typography.labelMedium)
                update.lastNotice?.let {Label(it,style=MaterialTheme.typography.bodySmall)}
                for(report in update.notices.values){
                    val region=report.region
                    val caption=buildList {
                        add(labels.text(region.label))
                        report.version?.let {add(it)}
                        if(report.version!=null){
                            add(labels.text("模型索引")+" "+report.candidateCount)
                            add(labels.text(FRESH_TAG)+" "+report.recent.size)
                        }
                    }
                    Label(caption.joinToString(" · "),style=MaterialTheme.typography.labelMedium)
                    report.note?.let {Label(it,style=MaterialTheme.typography.bodySmall)}
                    if(report.recent.isNotEmpty()){
                        Label(report.recent.take(6).joinToString(" · "){labels.actorName(it)}+
                            if(report.recent.size>6)" …" else "",style=MaterialTheme.typography.bodySmall)
                        if(studio.active?.region!=region)TextButton({studio.chooseRegion(region)},
                            enabled=studio.connected && !studio.busy){
                            Label(labels.text("切换到")+" · "+labels.text(region.label))
                        }
                    }
                }
            }
            if(studio.web.wikiCatalog.size>studio.web.builtInCatalog.size)
                Label("未收录的模型在角色列表的「本机发现」中，名称可能仅显示 ID。",
                    style=MaterialTheme.typography.bodySmall)
        }
    }
}
