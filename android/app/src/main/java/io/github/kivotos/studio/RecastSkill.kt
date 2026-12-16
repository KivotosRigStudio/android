package io.github.kivotos.studio

/** Both the normal workbench and a whole-stage recast read the same exact
 * on-device timeline. Neither keeps a Web camera or silently chooses a new EX. */
internal fun StudioWeb.readStageMotion(catalog:GameCatalog,key:String,name:String?,battle:String?,
                            previewWithoutCamera:Boolean=false):Pair<NativeActor,SampledAnimation>{
    check(key.isNotBlank() && (name!=null || battle!=null))
    check(this.catalog===catalog){"请重新选择本机资源"}
    var source=loadLocalActor(key)
    val cutMotion=name?.let {
        val library=files.directorLibrary(catalog,key)
        val directors=localDirectors(library,includeChildren=true) {it.equals(name,true) || it.equals("${name}_Piano",true)}
        val original=directors.uniqueTimeline(key,name)
            ?: error("${catalog.region.label} · $key · 缺少导演时间轴 $name")
        val mounts=mutableListOf<DirectorClip>()
        val cut=when{
            previewWithoutCamera->original.withoutMissingCamera()
            battle!=null && original.mayUseNestedBody()->{
                // The workbench uses the student's ordinary rig for both halves. Bring each
                // child's motion into the parent clock, including facial override layers.
                val shots=mutableListOf<DirectorTrack>()
                library.visitNestedPerformer(key,original,includeChildren=true){control,lane,_->
                    fun placed(track:DirectorTrack):DirectorTrack = track.copy(
                        clips=track.clips.mapNotNull {it.within(control)},children=track.children.map(::placed))
                    val shot=placed(lane)
                    if(shot.clips.isNotEmpty()){shots+=shot;mounts+=control}
                }
                if(shots.isEmpty())original else original.copy(performers=shots)
            }
            else->original
        }
        if(!previewWithoutCamera)cut.requireAuthoredMotion()
        val cameras=cut.cameraClips.associateWith {
            localCamera(library,key,requireNotNull(it.animation){"${catalog.region.label} · $key · $name · 缺少镜头动作 ${it.label}"})
        }
        require(previewWithoutCamera || cameras.isNotEmpty()){"${catalog.region.label} · $key · $name · 缺少导演镜头"}
        val motion=try {
            DirectorMotion(cut,source,cameras)
        }catch(missing:NoLocalDirectorPerformer){
            val embedded=library.verifiedPrimary(cut,source) ?: throw missing
            DirectorMotion(cut,cameras,embedded).also {
                embedded.establishMount(library,it)
                source=embedded.source
            }
        }
        if(!previewWithoutCamera){
            val piano="${name}_Piano"
            if(directors.any {it.name.equals(piano,true)}){
                val child=directors.uniqueTimeline(key,piano)
                    ?: error("${catalog.region.label} · $key · $name · 钢琴子时间轴不唯一")
                val controls=cut.effects.filter {it.prefabName?.endsWith("Piano_Ani",true)==true}
                val prefab=controls.mapNotNull {it.prefabName}.distinct().singleOrNull()
                    ?: error("${catalog.region.label} · $key · $name · 缺少钢琴子时间轴绑定")
                val track=child.tracks.single {it.clips.any {clip->clip.animation?.name?.endsWith("_piano",true)==true}}
                val prop=files.loadCutProp(catalog,key,prefab,track)
                motion.prop=DirectorProp(prop,controls,track.clips.single())
            }
            val stages=mounts.zip(motion.performers).associate {(control,shot)->
                val slot=requireNotNull(control.controlAsset)
                val mount=library.nativeBackdropMount(motion,slot,slot.fields()["sourceGameObject"])
                control to NativeStageControl(motion,mount,cinematicOnly=false).also {shot.shotMount=it}
            }
            motion.bindLocalControls(library,source.origin,stages)
        }
        motion
    }
    val cast=battle?.let {
        require(cutMotion?.verifiedPrimary==null){"原嵌套演员与战斗骨架不同，暂不支持连播"}
        source.openBattle(it,catalog.region)
    }
    val motion=if(cutMotion!=null && cast!=null)BattleSequence(cutMotion,cast) else cutMotion ?: requireNotNull(cast)
    return source to motion
}

internal fun NativeActor.openBattle(name:String,region:GameRegion):SampledAnimation {
    val clip=clips.values.firstOrNull {it.name.equals(name,true)}
        ?: error("${region.label} · $key · 缺少动作 $name")
    return clip.open(this)
}
