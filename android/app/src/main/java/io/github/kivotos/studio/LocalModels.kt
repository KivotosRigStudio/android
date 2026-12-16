package io.github.kivotos.studio

// Several distinct prefabs share a mesh bundle. Keep the selected prefab key for its own motions.
internal fun meshBundle(key:String)=when(key) {
    "ch0258_01","ch0258_02","ch0258_01_enemy" -> "ch0258"
    "ch0187_cafeonly","ch0259_cafeonly" -> key.removeSuffix("_cafeonly")
    "ch0305_challenge" -> "ch0305"
    "ch0263_scenario01" -> "ch0263"
    "atsukoenemy_original" -> "atsuko_original"
    "saorienemy_original" -> "saori_original"
    else -> if(key.startsWith("bgnpc_sportsfesta_"))"bgnpc_sportsfesta" else key
}

internal enum class LocalModelStatus(val hint:String) {
    READY(""),
    NO_MAPPING("缺少对应的本机模型映射"),
    PREFAB_NOT_INDEXED("本服目录未匹配角色预制体"),
    PREFAB_UNAVAILABLE("角色预制体未下载或不完整"),
    MESH_NOT_INDEXED("本服目录未匹配模型网格"),
    MESH_UNAVAILABLE("模型网格未下载或不完整")
}

// This answers only whether an eligible package is listed and present. It is
// not a successful decode, a rendered model or a guarantee of face animation.
internal fun GameCatalog.modelStatus(key:String):LocalModelStatus {
    if(key.isBlank())return LocalModelStatus.NO_MAPPING
    val model=meshBundle(key)
    val field=key.startsWith("field_")
    val prefab=when {
        field -> "field-character"
        model!=key && !key.startsWith("bgnpc_sportsfesta_") -> "character-${key.removeSuffix("_cafeonly")}"
        else -> null
    }
    if(prefab!=null && prefab !in prefabKeys) {
        return if(prefab in incompletePrefabKeys)LocalModelStatus.PREFAB_UNAVAILABLE else LocalModelStatus.PREFAB_NOT_INDEXED
    }
    if(field)return LocalModelStatus.READY
    var result=LocalModelStatus.MESH_NOT_INDEXED
    for(entry in actors[model].orEmpty()) {
        if("-meshes-" !in entry.name && "-_mxprolog-" !in entry.name)continue
        if(entry.available)return LocalModelStatus.READY
        result=LocalModelStatus.MESH_UNAVAILABLE
    }
    return result
}

internal fun GameCatalog.hasModel(key:String):Boolean=modelStatus(key)==LocalModelStatus.READY

internal fun GameFiles.prefab(catalog:GameCatalog,address:String,motions:List<GameBundle> = emptyList(),
                              names:List<String> = requirePrefabNames(catalog.region,address,
                                  unityDependencyIndex(playerCatalog(catalog.region),catalog.region,listOf(address)))
):Pair<UnityLibrary,UnityObject> {
    val owner=requireNotNull(catalog.byName[names.first()]?.takeIf {it.available}){
        "${catalog.region.label} · $address · 缺少预制体包 ${names.first()}"
    }
    val lib=library(catalog,listOf(owner)+motions){names}
    val root=lib.containers().firstOrNull {(path,obj)->obj.classId==1 && path.endsWith(address,true)}?.second
    return lib to requireNotNull(root){"${catalog.region.label} · 缺少预制体 $address"}
}

internal fun GameCatalog.storyPrefab(key:String):String?=when {
    key.startsWith("field_") -> "/Field/Character/$key.prefab"
    key=="arona" && "ui-uigachadirectingset-gachadirectingcommonprefab" !in prefabKeys ->
        "/NPCs/Arona/Arona_Original_Gacha.prefab"
    key=="arona" -> "/UIGachaDirectingSet/GachaDirectingCommonPrefab/Arona_Original_Gacha.prefab"
    key=="plana" -> "/UIGachaDirectingSet/GachaDirectingCommonPrefab/Plana_Original.prefab"
    key=="np0206" -> "/ProdResources/ScCutScene_52000_01/Prefab/ScCutScene_NP0206_Mesh.prefab"
    key=="np0229" -> "/ProdResources/ScCutScene_52000_03/Prefab/ScCutScene_NP0229_Mesh.prefab"
    else -> null
}

private fun GameCatalog.storyMotions(key:String)=bundles.filter {bundle->
    val name=bundle.name
    "-animationclips-" in name && when {
        key.startsWith("field_npc_") -> name.startsWith("assets-_mx-field-npcs-")
        key.startsWith("field_player_") -> name.startsWith("assets-_mx-field-characters-") ||
            name.startsWith("field-cafe-characteranimation-$key-")
        key=="np0206" -> name.startsWith("assets-_mx-prodresources-sccutscene_52000_01-") ||
            name.startsWith("assets-_mx-prodresources-sccutscene_52000_02-")
        key=="np0229" -> name.startsWith("assets-_mx-prodresources-sccutscene_52000_03-")
        else -> name.startsWith("assets-_mx-npcs-$key-")
    }
}

private fun GameFiles.modelLibrary(catalog:GameCatalog,key:String,geometryOnly:Boolean,skeletonOnly:Boolean):UnityLibrary {
    val source="${catalog.region.label} · $key"
    require(catalog.hasModel(key)){"$source · 缺少本机网格包"}
    val model=meshBundle(key)
    val parts=buildList {
        for(bundle in catalog.actors.getValue(model)){
            val name=bundle.name
            val include=when {
                "-meshes-" in name || "-_mxprolog-" in name -> true
                "-animationclips-" in name -> !skeletonOnly
                else -> !geometryOnly
            }
            if(include)add(bundle)
        }
        if(!geometryOnly){
            addAll(catalog.actors["_mxcommon"].orEmpty().filter {it.available && it.name.contains("-characters-") &&
                ("-_mxprolog-" in it.name || "-textures-" in it.name)})
        }
        if(!skeletonOnly && model!=key)addAll(catalog.actors[key].orEmpty().filter {"-animationclips-" in it.name})
    }
    return libraryWithOrigin(catalog,parts,key){
        val address=when {
            key=="np0269" -> "/Characters/NP0269/Model/NP0269_Body_Test.fbx"
            key.endsWith("_cutin") -> "/Characters/$key/Model/${key}_Mesh.fbx"
            key.startsWith("bgnpc_sportsfesta_") -> "/NPCs/$model/Model/${key}_Mesh.fbx"
            else -> "/Character/${key.removeSuffix("_cafeonly")}/$key.prefab"
        }
        unityDependencies(playerCatalog(catalog.region),catalog.region,listOf(address)).single()
    }
}

private fun UnityLibrary.findModel(names:Set<String>)=assets.values.asSequence().flatMap {it.objects.values}
    .firstOrNull {it.classId==1 && it.fields()["m_Name"].toString().lowercase() in names}

internal fun String.isActorPrefabBundle(key:String) =
    startsWith("character-$key-_mxload-prefabs-") ||
    startsWith("prologgroup-assets-_mx-addressableasset-character-$key-_mxprolog-") ||
    (key=="wakamo_original" && startsWith("prologdepengroup-assets-_mx-addressableasset-character-_mxprolog-"))

private fun GameFiles.actorPrefab(catalog:GameCatalog,key:String):UnityObject? {
    val folder=key.removeSuffix("_cafeonly")
    val bundles=catalog.bundles.filter {it.name.isActorPrefabBundle(folder)}
    if(bundles.isEmpty())return null
    val address="/Character/$folder/$key.prefab"
    return library(catalog,bundles).containers().filter {(path,obj)->obj.classId==1 && path.endsWith(address,true)}
        .take(2).toList().singleOrNull()?.second
}

internal fun GameFiles.loadCutProp(catalog:GameCatalog,key:String,prefabName:String,track:DirectorTrack):NativeActor {
    val (lib,root)=prefab(catalog,"/Characters/$key/Effect/Prefab/$prefabName.prefab")
    val director=root.fields()["m_Component"].rows().mapNotNull {lib.resolve(root.asset,it["component"].fields())}
        .single {it.classId==320}
    val binding=director.fields()["m_SceneBindings"].rows().singleOrNull {it["key"].fields()["m_PathID"]==track.pathId}
    val animator=binding?.let {lib.resolve(director.asset,it["value"].fields())}
    val target=animator?.let {lib.resolve(it.asset,it.fields()["m_GameObject"].fields())}
    requireNotNull(target){"${catalog.region.label} · $key · $prefabName · 缺少子时间轴绑定 ${track.name}"}
    return ActorReader(lib).load(target.fields().getValue("m_Name") as String,rootObject=target)
}

internal fun GameFiles.loadRecastPrefab(catalog:GameCatalog,key:String,names:List<String>):NativeActor {
    val address="/Character/$key/$key.prefab"
    val (lib,root)=prefab(catalog,address,names=names)
    require(lib.containers().filter {(path,obj)->obj.classId==1 && path.endsWith(address,true)}
        .take(2).toList().singleOrNull()?.second===root){"当前服缺少唯一换入角色预制体"}
    return ActorReader(lib).load(key,rootObject=root,haloPrefab=root,personalHaloAuthority=true,unityRig=true).also {
        it.origin="${catalog.region.name}/${catalog.version}"
    }
}

internal fun GameFiles.loadActor(catalog:GameCatalog,key:String,motionOnly:Boolean,skeletonOnly:Boolean):NativeActor {
    val source="${catalog.region.label} · $key"
    val geometryOnly=motionOnly || skeletonOnly
    // These variants use different mesh bindings on the prefab.
    val usePrefab=key.startsWith("ch0258_") || key in setOf("atsukoenemy_original","np0036")
    val address=if(usePrefab)"/Character/$key/$key.prefab" else catalog.storyPrefab(key)
    val (lib,root)=if(address!=null) {
        val motions=when {
            skeletonOnly -> emptyList()
            usePrefab -> listOf(meshBundle(key),key).distinct().flatMap {catalog.actors[it].orEmpty()}
                .filter {"-animationclips-" in it.name}
            else -> catalog.storyMotions(key)
        }
        prefab(catalog,address,motions)
    } else {
        val data=modelLibrary(catalog,key,geometryOnly,skeletonOnly)
        val special=when {
            key=="ch0230" || key=="ch0187" || key=="ch0259" || key.endsWith("_cafeonly") -> setOf("${key}_mesh")
            key.startsWith("bgnpc_sportsfesta_") -> setOf(key,"${key}_mesh")
            key=="np0269" -> setOf("np0269_body_test","np0269_mesh")
            else -> emptySet()
        }
        val selected=if(special.isEmpty())null else requireNotNull(data.findModel(special)){
            "$source · 缺少对应的模型根节点 ${special.joinToString()}"
        }
        data to selected
    }
    val prefab=when {
        usePrefab -> root
        address==null && !geometryOnly -> actorPrefab(catalog,key)
        else -> null
    }
    val haloAuthority=!geometryOnly && prefab!=null && (address==null || usePrefab &&
        lib.containers().filter {(path,obj)->obj.classId==1 && path.endsWith(address,true)}
            .take(2).toList().singleOrNull()?.second===prefab)
    val rig=ActorReader(lib).load(key,geometryOnly,root,haloPrefab=prefab,personalHaloAuthority=haloAuthority)
    val all=if(motionOnly && !skeletonOnly)lib.animationClips() else rig.clips
    val clips=when {
        key.startsWith("field_") -> all.filterKeys {it.contains(key,true)}
        key=="np0206" || key=="np0229" -> all.filterKeys {it.startsWith(key+"_",true) && !it.contains("_cam_",true)}
        key=="arona" || key=="plana" -> all.filterKeys {it.startsWith(key+"_",true) && !it.endsWith("_cam",true)}
        key.endsWith("_cafeonly") -> all.filterKeys {it.startsWith(meshBundle(key)+"_Cafe_",true)}
        key.startsWith("ch0258_") -> all.filterKeys {
            it.startsWith(key.removeSuffix("_enemy")+"_",true) || key=="ch0258_02" && it.startsWith("ch0258_01_cafe_",true)
        }
        key=="atsukoenemy_original" || key=="saorienemy_original" -> all.filterKeys {it.startsWith(key+"_",true)}
        else -> all
    }
    val actor=if(clips===rig.clips)rig else NativeActor(key,rig.nodes,rig.meshes,clips).also {
        it.localLayers=rig.localLayers;it.linkedHaloSocket=rig.linkedHaloSocket
    }
    actor.origin="${catalog.region.name}/${catalog.version}"
    if(geometryOnly)actor.loadModel={loadActor(catalog,key,false,false)}
    return actor
}
