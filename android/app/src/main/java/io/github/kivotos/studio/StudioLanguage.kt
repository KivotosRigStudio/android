package io.github.kivotos.studio

import android.content.Context
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import org.json.JSONObject

// The metadata and the installed model do not always share an ID. Alias only
// display records, never a model, animation, address, or externally supplied key.
internal fun <T:Any> fillCharacterLabels(find:(String)->T?,insert:(String,T)->Unit) {
    fun alias(model:String,label:String){
        if(find(model)==null)find(label)?.let {insert(model,it)}
    }
    alias("ch0058","ex_ch0058")
    alias("ch0317","fx_ch0317")
    alias("moe_original","moe")
}

internal fun Context.characterLabels()=assets.open("character-names.json").bufferedReader().use {
    JSONObject(it.readText()).apply {fillCharacterLabels(::optJSONArray){key,row->put(key,row)}}
}

internal class StudioLabels(context:Context,val language:String,additional:String?=null) {
    val characters=context.characterLabels()
    private val modelKeys by lazy {
        context.assets.open("local-keys.json").bufferedReader().use {JSONObject(it.readText()).getJSONObject("actors")}
    }
    private val nameColumn=when(language){"ja"->1;"en"->2;"ko"->4;else->0}
    private val sceneNames=mutableMapOf<String,String>()
    private val storyNames by lazy {
        val catalog=StudioWeb(context)
        catalog.story.associate {catalog.actorKey(it) to it.getJSONObject("names").getString(language)}
    }
    fun roleName(key:String)=sceneNames[key] ?: actorName(key)
    fun actorName(key:String):String =
        characters.optJSONArray(key.lowercase())?.optString(nameColumn)?.ifBlank {key}
            ?.replace("（"," (")?.replace('）',')') ?: storyNames[key.lowercase()] ?: key
    fun actorName(actor:NativeActor?):String=if(actor==null)text("未选择演员") else actorName(actor.key)
    fun studentName(row:JSONObject):String {
        return row.optString(language).ifBlank {
            val key=modelKeys.optString(row.optString("id"),row.optString("dev")).lowercase()
            val entry=characters.optJSONArray(key) ?: characters.optJSONArray(key+"_original")
            entry?.optString(nameColumn).orEmpty().ifBlank { row.optString("en",row.optString("id")) }
        }
    }
    private val words=mutableMapOf<String,String>()
    private val dynamic=Regex("""[\u3400-\u9fff]+""")
    init {
        val web=context.assets.open("messages.json").bufferedReader().use {JSONObject(it.readText())}
        for(key in web.keys()){
            val obj=web.getJSONObject(key)
            words[obj.getString("zh")]=obj.getString(language)
        }
        val column=listOf("zh","ja","ko","en").indexOf(language)
        context.assets.open("recast-roles.tsv").bufferedReader().useLines {lines->
            lines.filter {it.isNotBlank()}.forEach {row->
                val v=row.split('\t');sceneNames[v[0]]=v[column+1]
            }
        }
        for(asset in listOf("recast-labels.tsv","cafe-labels.tsv"))context.assets.open(asset).bufferedReader().useLines { lines ->
            lines.filter {it.isNotBlank()}.forEach {line->
                val v=line.split('\t');words[v[0]]=v[column]
            }
        }
        for(asset in listOfNotNull("native-labels.tsv",additional))context.assets.open(asset).bufferedReader().useLines { lines ->
            lines.filter { it.isNotBlank() }.forEach { line ->
                val v=line.split('|');words[v[0]]=v[column]
            }
        }
    }
    private val statuses=if(language=="zh")null else StudioStatusText(words)
    fun text(s:String):String {
        if(language=="zh")return s
        if('\n' in s)return s.lines().joinToString("\n"){text(it)}
        statuses?.translate(s)?.let {return it}
        if(" · " in s)return s.split(" · ").joinToString(" · "){text(it)}
        return dynamic.replace(s) {m-> words[m.value] ?: m.value}
    }
}
internal val LocalLabels=staticCompositionLocalOf<StudioLabels>{error("Studio language is missing")}
@Composable
internal fun Label(text:String,modifier:Modifier=Modifier,style:TextStyle=LocalTextStyle.current,
                   fontWeight:FontWeight?=null,maxLines:Int=Int.MAX_VALUE) {
    Text(LocalLabels.current.text(text),modifier=modifier,style=style.copy(fontFeatureSettings="tnum"),fontWeight=fontWeight,maxLines=maxLines,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
}

