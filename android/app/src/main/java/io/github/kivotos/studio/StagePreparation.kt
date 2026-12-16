package io.github.kivotos.studio

import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask

internal fun <T> FutureTask<T>.awaitStagePose():T {
    run()
    return try { get() }
    catch(e:ExecutionException){ throw RuntimeException(e.cause ?: e) }
    catch(e:InterruptedException){ Thread.currentThread().interrupt();throw RuntimeException(e) }
}

// Mesh ownership outlives a playback wrapper (e.g. an EX copy). Retry only
// when the actor has left the stage or the GL context has been recreated.
internal inline fun <T:Any> prepareStageActor(actor:NativeActor,preview:Boolean,
    failures:MutableSet<NativeActor>,report:(String)->Unit,prepare:()->T):T? {
    if(preview && actor in failures)return null
    return try {prepare()}
    catch(e:RuntimeException){
        if(!preview)throw e // An export must never succeed with a missing actor.
        if(failures.add(actor))report(e.localizedMessage ?: "无法准备角色网格")
        null
    }
}

// A GL buffer name is owned here from before glGenBuffers until all meshes
// are prepared. On success the draw cache takes ownership.
internal inline fun <T> withPreparedBuffers(
    release:(IntArray)->Unit, prepare:(MutableList<IntArray>)->T
):T {
    val pending=mutableListOf<IntArray>()
    return try {prepare(pending)}
    catch(e:Throwable){
        for(ids in pending.asReversed())release(ids)
        throw e
    }
}
