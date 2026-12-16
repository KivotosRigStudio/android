package io.github.kivotos.studio

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun RigEditor(p:RigPlayback,studio:ResourceModel,slots:()->Unit,props:()->Unit,borrow:()->Unit) {
    val update=studio::adjust
    val labels=LocalLabels.current
    val slot=studio.currentSlot
    val e=p.edits
    val bones=remember(p.actor){p.actor.nodes.indices.toList()}
    val targets=remember(p.actor){p.targetKeys}
    val donors=remember(p.driver){p.sourceKeys}
    val sources=remember(donors){listOf("自动")+donors.keys}
    var selectedIndex by remember(p.actor){mutableIntStateOf(bones.first())}
    val selected=targets.keys[selectedIndex]
    val joint=p.jointEdit(selectedIndex) ?: JointEdit()
    val needsModel=p.driver.meshes.isEmpty() && p.driver.loadModel!=null
    fun bone(change:JointEdit){
        update(e.copy(overrides=if(change==JointEdit())e.overrides-selected else e.overrides+(selected to change)))
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)){
        if(p.animation is ShotCamera){
            StudioSwitchRow("演出镜头",e.exCamera){update(e.copy(exCamera=it))}
            if(p.animation.websiteShot?.hasEffects==true || p.animation.localDirector?.hasLocalControls==true)
                StudioSwitchRow("EX 背景图层（预览）",e.exEffects){update(e.copy(exEffects=it))}
        }
        StudioHeading("面部与表情",Mark.FACE)
        StudioSwitchRow("表情同步",e.expressions){update(e.copy(expressions=it))}
        if(p.actor.face!=null) {
            val motion=p.motionFace
            val borrowed=slot.borrowed?.face
            val choices=listOf("演员 A","动作 B","动作 C")
            fun selectSource(eye:Boolean,name:String){
                fun choose(){
                    val available=studio.playback?.motionFace
                    val donor=if(name=="动作 C")e.faceDonor ?: borrowed else e.faceDonor
                    if(name=="动作 B" && (if(eye)available?.eyes==null else available?.mouth==null)){
                        studio.status("${p.driver.key} · "+labels.text(if(eye)"缺少眼睛贴图" else "缺少嘴型贴图"))
                    }else update(if(eye)e.copy(eyeSource=name,faceDonor=donor) else e.copy(mouthSource=name,faceDonor=donor))
                }
                if(name=="动作 B" && needsModel && (if(eye)motion?.eyes==null else motion?.mouth==null))studio.loadDriverProps(::choose)
                else choose()
            }
            fun sourceLabel(name:String)=if(name=="演员 A")"角色 A" else name
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Column(Modifier.weight(1f)){
                    Label("眼睛贴图",style=MaterialTheme.typography.labelSmall)
                    MenuChoice("",choices,e.eyeSource,{selectSource(true,it)},::sourceLabel)
                }
                Column(Modifier.weight(1f)){
                    Label("嘴型贴图",style=MaterialTheme.typography.labelSmall)
                    MenuChoice("",listOf("自动")+choices,e.mouthSource,{selectSource(false,it)},::sourceLabel)
                }
            }
            if(e.eyeSource=="动作 C" || e.mouthSource=="动作 C"){
                var search by remember(p.actor){mutableStateOf("")}
                val donor=e.faceDonor
                val matches=remember(search,studio.active){
                    val query=search.trim()
                    studio.web.wikiCatalog.filter {row->
                        row.getString("search").contains(query,true) || studio.web.findLocalKey(row)?.contains(query,true)==true
                    }
                }
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Label(labels.text("动作 C")+" · "+(donor?.let {labels.actorName(it.actor)} ?: labels.text("选择角色")),
                        Modifier.weight(1f),style=MaterialTheme.typography.labelMedium,maxLines=1)
                    if(borrowed!=null && borrowed!==donor)TextButton({update(e.copy(faceDonor=borrowed))}){
                        Label(labels.actorName(borrowed.actor),style=MaterialTheme.typography.labelSmall)
                    }
                    TextButton({update(e.copy(faceDonor=null,
                        eyeSource=if(e.eyeSource=="动作 C")"演员 A" else e.eyeSource,
                        mouthSource=if(e.mouthSource=="动作 C")"自动" else e.mouthSource))}){Label("清理")}
                }
                StudioSearch(search,{search=it},"搜索角色、学院或服装…")
                LazyColumn(Modifier.fillMaxWidth().heightIn(max=146.dp)){
                    if(matches.isEmpty())item {Label("没有匹配的模型")}
                    items(matches,key={it.getString("id")}){row->
                        val name=row.getJSONObject("names").getString(labels.language)
                        TextButton({studio.selectFaceModel(row)},Modifier.fillMaxWidth(),enabled=studio.canSelect,
                            contentPadding=PaddingValues(vertical=4.dp,horizontal=6.dp)){
                            Label(name,Modifier.weight(1f),style=MaterialTheme.typography.labelMedium)
                            Label(row.getString("id"),style=MaterialTheme.typography.labelSmall,maxLines=1)
                        }
                    }
                }
                if(donor!=null){
                    if(e.eyeSource=="动作 C" && donor.eyes==null)Label("缺少眼睛贴图",style=MaterialTheme.typography.labelSmall)
                    if(e.mouthSource=="动作 C" && donor.mouth==null)Label("缺少嘴型贴图",style=MaterialTheme.typography.labelSmall)
                }
            }
            if(e.eyeSource=="动作 B" && motion?.eyes==null || e.mouthSource=="动作 B" && motion?.mouth==null)
                Label("所选贴图不可用时，使用角色 A 的对应贴图。",style=MaterialTheme.typography.labelSmall)
            if(studio.busy || studio.message.contains("缺少") || studio.message.contains("失败"))
                Label(studio.message,style=MaterialTheme.typography.labelSmall,maxLines=3)
        }
        if(studio.busy)Row(verticalAlignment=Alignment.CenterVertically){
            LinearProgressIndicator(Modifier.weight(1f))
            TextButton(studio::cancelLoad){Label("取消加载")}
        }
        if(p.bandBagOption)StudioSwitchRow("保留动作原有背包",e.showBandBag){update(e.copy(showBandBag=it))}
        val ordinary=slot.usesDriverProps(p)
        val propsB=if(ordinary)p.driver.propGroups.keys.filterNot {it=="weapon"} else emptyList()
        if(ordinary && (needsModel || propsB.isNotEmpty())){
            HorizontalDivider(Modifier.padding(vertical=8.dp))
            StudioHeading("动作 B 的内置道具",Mark.CUBE)
            if(needsModel)Chip("读取模型网格",{studio.loadDriverProps{}},enabled=!studio.busy)
            val borrowedCafe=slot.borrowedOrdinaryCafe(p)
            for(name in propsB)StudioSwitchRow(name,driverPropEnabled(p,borrowedCafe,name,slot.hiddenProps[name])){slot.hiddenProps[name]=!it}
        }
        for(kind in listOf("武器","光环")){
            HorizontalDivider(Modifier.padding(vertical=8.dp))
            val weapon=kind=="武器"
            val equipment=if(weapon)slot.weapon else slot.halo
            fun assign(value:Equipment){
                val driver=slot.driver ?: return
                val choice=value.forDriver(driver,if(weapon)"weapon" else "halo")
                if(weapon)slot.weapon=choice else slot.halo=choice
                if(choice!==value)studio.status("${driver.key} · 缺少$kind，已使用角色 A")
            }
            val automatic=weapon && slot.borrowedOrdinaryCafe(p)
            val sources=listOf("A","B","C","隐藏")
            val selected=if(automatic && equipment.isAutomaticAWeapon())"自动" else equipment.source
            StudioSegmented(if(weapon)"武器来源" else "光环来源",if(automatic)listOf("自动")+sources else sources,selected,{source->
                when{
                    source=="自动"->assign(Equipment())
                    source=="C" && equipment.donor==null && slot.borrowed==null->{studio.borrowTarget=kind;borrow()}
                    source=="B" && needsModel->studio.loadDriverProps {assign(equipment.copy(source=source,manualSource=weapon))}
                    else->assign(equipment.copy(source=source,manualSource=weapon))
                }
            }){when(it){"A"->"角色 A";"B"->"动作 B";"C"->"借用 C";else->it}}
            if(equipment.source=="C")TextButton({studio.borrowTarget=kind;borrow()}){
                Label(labels.text("供体模型 C")+" · "+labels.actorName(equipment.donor ?: slot.borrowed))
            }
            if(equipment.source!="隐藏")StudioDisclosure(if(weapon)"武器握持与偏移" else "光环位置与缩放"){
                if(weapon)Choice("挂点",listOf(false,true),equipment.hand,{assign(equipment.copy(hand=it))}){if(it)"右手" else "武器轨"}
                PlacementFields(equipment.place){assign(equipment.copy(place=it))}
            }
        }
        HorizontalDivider(Modifier.padding(vertical=8.dp))
        StudioSegmented("根骨骼模式",listOf(false,true),e.lockedRoot,{update(e.copy(lockedRoot=it))}){if(it)"道具锁定" else "按身高缩放"}
        val spring=e.spring
        StudioSwitchRow("发裙物理",spring.enabled){update(e.copy(spring=spring.copy(enabled=it)))}
        StudioSwitchRow("左右镜像",e.mirror){update(e.copy(mirror=it))}
        StudioDisclosure("身体分区混合"){
            for(groups in BoneGroup.entries.filter {it!=BoneGroup.SECONDARY}.chunked(3))Row(Modifier.fillMaxWidth().padding(vertical=3.dp),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                for(group in groups){
                    val source=e.mix[group] ?: BoneSource.B
                    val label=when(source){BoneSource.A->"A";BoneSource.B->"B";BoneSource.REST->labels.text("静止")}
                    Chip(labels.text(group.label)+" · "+label,{update(e.copy(mix=e.mix+(group to BoneSource.entries[(source.ordinal+1)%BoneSource.entries.size])))},
                        source!=BoneSource.REST,modifier=Modifier.weight(1f))
                }
            }
            MenuChoice("角色 A 辅助动作",listOf("")+p.actor.clips.keys.sorted(),e.secondary,{update(e.copy(secondary=it))}){it.ifEmpty {"默认待机"}}
        }
        StudioDisclosure("根位置偏移与物理参数"){
            Axes("位置微调",e.offset,1f){i,v->update(e.copy(offset=e.offset.toMutableList().also {it[i]=v}))}
            StudioSliderRow("手臂外扩","%.1f°".format(e.armSpread),e.armSpread,{update(e.copy(armSpread=it))},valueRange=0f..30f)
            TextButton({update(e.copy(offset=RigEdits().offset,armSpread=0f))}){
                Label("重置身体偏移及手臂展开",style=MaterialTheme.typography.labelMedium)
            }
            StudioSwitchRow("持握 IK",e.gripIK){update(e.copy(gripIK=it))}
            StudioSwitchRow("防穿模",e.antiClip){update(e.copy(antiClip=it))}
            if(spring.enabled){
                StudioSwitchRow("GPU 布料",spring.gpu){update(e.copy(spring=spring.copy(gpu=it)))}
                for((index,title) in listOf("刚度","阻尼","重力","风力","风向").withIndex()){
                    val v=listOf(spring.stiffness,spring.damping,spring.gravity,spring.wind,spring.direction)[index]
                    StudioSliderRow(title,"%.2f".format(v),v,{n->update(e.copy(spring=when(index){
                        0->spring.copy(stiffness=n);1->spring.copy(damping=n);2->spring.copy(gravity=n)
                        3->spring.copy(wind=n);else->spring.copy(direction=n)
                    }))},valueRange=when(index){2,3->0f..5f;4-> -180f..180f;else->0f..1f})
                }
            }
        }
        StudioDisclosure("自定义骨骼映射与骨架"){
            StudioSwitchRow("显示 3D 骨架",e.skeleton){update(e.copy(skeleton=it))}
            var search by remember(p.actor){mutableStateOf("")}
            StudioSearch(search,{search=it},"搜索目标骨骼…")
            val matches=remember(bones,search,p.actor){bones.filter {targets.labels[it].contains(search.trim(),ignoreCase=true)}}
            if(matches.isEmpty())Label("没有匹配的骨骼")
            else LazyColumn(Modifier.fillMaxWidth().heightIn(max=180.dp)){
                items(matches,key={it}){index->
                    Surface(color=if(index==selectedIndex)MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow){
                        Column(Modifier.fillMaxWidth().clickable {selectedIndex=index}.padding(horizontal=8.dp,vertical=5.dp)){
                            Label(targets.labels[index],style=MaterialTheme.typography.labelMedium)
                            val mapped=p.pairs[index]?.let {donors.labels[it]} ?: labels.text("未映射")
                            Label("← "+mapped+if(p.jointEdit(index)?.muted==true)" · "+labels.text("静音") else "",style=MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
            Row(verticalAlignment=Alignment.CenterVertically){
                Label(labels.text("目标骨骼")+" · "+targets.labels[selectedIndex],Modifier.weight(1f),style=MaterialTheme.typography.labelMedium,maxLines=2)
                TextButton({bone(JointEdit())},enabled=selected in e.overrides){Label("归零")}
            }
            MenuChoice("来源骨骼（B）",sources,joint.source ?: "自动",{bone(joint.copy(source=it.takeUnless {it=="自动"}))}){key->
                donors.index(key)?.let {donors.labels[it]} ?: key
            }
            StudioSwitchRow("锁定初始姿势",joint.muted){bone(joint.copy(muted=it))}
            key(selected){Axes("旋转微调",joint.angles,180f){i,v->bone(joint.copy(angles=joint.angles.toMutableList().also {it[i]=v}))}}
            TextButton({update(e.copy(overrides=emptyMap()))}){Label("重置骨骼映射")}
        }
        StudioDisclosure("内置部件"){
            for(name in p.actor.meshes.map {p.actor.nodes[it.node].name}.distinct()){
                StudioSwitchRow(name,name !in e.hidden){visible->update(e.copy(hidden=if(visible)e.hidden-name else e.hidden+name))}
            }
        }
        StudioDisclosure("场景槽位与挂载道具"){
            TextButton(slots){Label("槽位 · ${studio.slotIndex+1}")}
            TextButton(props){Label("道具与家具")}
        }
        TextButton({update(RigEdits())}){Label("重置")}
    }
}
