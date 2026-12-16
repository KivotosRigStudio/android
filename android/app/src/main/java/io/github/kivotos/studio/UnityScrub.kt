package io.github.kivotos.studio

/** A deterministic seek rebuilds Timeline and its particle history. During
 * touch tracking move the thumb/clock locally and commit only the last tick
 * on release. Keyboard and accessibility changes have no start/stop pair. */
internal class UnityScrub {
    var dragging=false
        private set
    private var pending:Int?=null
    fun start(allowed:Boolean){pending=null;dragging=allowed}
    fun change(value:Int):Int? {
        if(!dragging)return value
        pending=value
        return null
    }
    fun stop(allowed:Boolean):Int? {
        val value=if(allowed && dragging)pending else null
        cancel()
        return value
    }
    fun cancel(){dragging=false;pending=null}
}
