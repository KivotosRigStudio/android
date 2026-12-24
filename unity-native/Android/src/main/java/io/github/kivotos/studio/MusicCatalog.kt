package io.github.kivotos.studio

import android.content.Context
import androidx.compose.runtime.*
import org.json.JSONObject
import java.util.Locale

internal data class MusicTitle(val title:String,val composer:String) {
    val artist get()=composer.ifBlank {"Blue Archive OST"}
}

internal fun JSONObject.loopWindow(duration:Float):ClosedFloatingPointRange<Float>? {
    if(!optBoolean("loop"))return null
    val start=optDouble("loop_start",0.0).toFloat()
    val end=minOf(duration,optDouble("loop_end",0.0).toFloat())
    return if(start>=0f && end>start)start..end else null
}

internal class MusicCatalog(context:Context) {
    // Track numbers follow the game index, not the disc track order.
    // https://bluearchive.wiki/wiki/Music and https://bluearchive.wikiru.jp/?音楽
    private val names=context.assets.open("bgm-titles.tsv").bufferedReader().useLines { lines->
        lines.associate {
            val (code,title,artist)=it.split('\t')
            code to MusicTitle(title,artist)
        }
    }
    private val variants=mapOf("8bit" to "8-bit","Song" to "Vocal","Title" to "Title","Lobby" to "Lobby",
        "Intro" to "Intro","Verse" to "Verse","Chorus" to "Chorus","Short" to "Short","Short2" to "Short 2",
        "VeryShort" to "Very Short","Light" to "Light","Blank" to "Blank","Inst" to "Instrumental",
        "Inst2" to "Instrumental 2","Short_Inst" to "Short Instrumental")
    private val ambience=mapOf(
        "AMB_Helicopter" to listOf("直升机","ヘリコプター","헬리콥터","Helicopter"),
        "AMB_Rain" to listOf("雨声","雨音","빗소리","Rain"),
        "AMB_Fire" to listOf("火焰","炎","불소리","Fire"),
        "AMB_Subway" to listOf("地铁","地下鉄","지하철","Subway"),
        "AMB_Train_L" to listOf("列车","列車","열차","Train"))
    private val theme=Regex("""(Theme_\d+)_(.+)""")
    private val space=Regex("""[\s_-]+""")
    var language by mutableStateOf(context.getSharedPreferences("studio",0).getString("lang","zh")!!)

    fun resolve(song:JSONObject):MusicTitle {
        val code=song.getString("name")
        names[code]?.let {return if(it.title.isEmpty())it.copy(title=code) else it}
        val locale=when(language){"ja"->1;"ko"->2;"en"->3;else->0}
        ambience[code]?.let {
            return MusicTitle(listOf("环境音","環境音","환경음","Ambience")[locale]+" · "+it[locale],"")
        }
        if(code=="Mute")return MusicTitle(listOf("静音","無音","무음","Silence")[locale],"")
        val match=theme.matchEntire(code)
        if(match!=null){
            val base=names[match.groupValues[1]]
            val suffix=variants[match.groupValues[2]]
            if(base!=null && base.title.isNotEmpty() && suffix!=null)
                return base.copy(title=base.title+" ("+suffix+")")
        }
        return MusicTitle(code,"")
    }

    fun normalize(s:String)=s.lowercase(Locale.ROOT).replace(space,"")
    fun searchKey(song:JSONObject):String {
        val title=resolve(song)
        return normalize(listOfNotNull(title.title,title.composer,song.getString("name"),song.optJSONArray("ids")).joinToString("|"))
    }
}

internal fun musicTime(seconds:Float):String {
    val n=seconds.toInt().coerceAtLeast(0)
    return String.format(Locale.ROOT,"%02d:%02d",n/60,n%60)
}
