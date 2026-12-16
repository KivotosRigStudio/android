package io.github.kivotos.studio

/** Labels describe the actual player, not the source format of the local assets. */
internal enum class ExPlayback(val label:String,val playable:Boolean=true) {
    NATIVE_SINGLE("Unity 原生单段"),
    STAGE_SEQUENCE("工作台连播"),
    STAGE_BATTLE("工作台技能动作"),
    STAGE_PREVIEW("工作台动作预览"),
    STAGE_DIRECTOR("工作台预览 · 动作与镜头"),
    PLAYER_MISSING("此构建未包含 Unity 播放器，不能播放本机原演出",false),
    ENTRY_MISSING("此入口不能启动本机原演出",false),
    EMPTY("缺少本机演出或技能动作",false),
    PREVIEW_CONFLICT("仅动作预览不支持连播",false);

    // A catalog row has no proof of the local camera until the director has been read.
    fun menuLabel(catalog:Boolean)=if(catalog && this==NATIVE_SINGLE)
        "优先 Unity 原生单段，缺镜头时可尝试工作台预览" else label

    fun requirePlayable()=also {check(playable){label}}
}

/** The workbench owns both halves of a sequence, even when Unity is present. */
internal fun stageExPlayback(cut:Boolean,battle:Boolean,previewWithoutCamera:Boolean):ExPlayback=when{
    previewWithoutCamera && (!cut || battle)->ExPlayback.PREVIEW_CONFLICT
    previewWithoutCamera->ExPlayback.STAGE_PREVIEW
    cut && battle->ExPlayback.STAGE_SEQUENCE
    battle->ExPlayback.STAGE_BATTLE
    cut->ExPlayback.STAGE_DIRECTOR
    else->ExPlayback.EMPTY
}

internal fun exPlayback(cut:Boolean,battle:Boolean,player:Boolean,entry:Boolean,previewWithoutCamera:Boolean=false):ExPlayback {
    if(previewWithoutCamera)return stageExPlayback(cut,battle,true)
    return when(UnityExRoute.resolve(cut,battle,player,entry)){
        UnityExRoute.Mode.ORIGINAL->ExPlayback.NATIVE_SINGLE
        UnityExRoute.Mode.WORKBENCH->stageExPlayback(cut,battle,false)
        UnityExRoute.Mode.PLAYER_MISSING->ExPlayback.PLAYER_MISSING
        UnityExRoute.Mode.ORIGIN_ENTRY_MISSING->ExPlayback.ENTRY_MISSING
        UnityExRoute.Mode.EMPTY->ExPlayback.EMPTY
    }
}
