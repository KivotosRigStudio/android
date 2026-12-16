package io.github.kivotos.studio

/**
 * Both values share the duration's width, including a possible rounding carry
 * at x.995s. On the monospaced player clock this leaves the adjacent seek bar
 * the same number of pixels across a digit boundary, even while dragging.
 */
internal fun transportClock(positionMs:Int, maximumMs:Int):String {
    fun printMs(value:Int):String {
        val ticks=(value.toLong()+5L)/10L
        val fraction=ticks%100L
        return "${ticks/100L}."+if(fraction<10L)"0$fraction" else fraction.toString()
    }
    val end=maximumMs.coerceAtLeast(0)
    val total=printMs(end)
    val current=printMs(positionMs.coerceIn(0,end)).padStart(total.length)
    return "$current / $total  "
}
