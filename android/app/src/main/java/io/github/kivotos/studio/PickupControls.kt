package io.github.kivotos.studio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.roundToInt

private fun hundredth(value:Float)=(value*100f).roundToInt()/100f

// The editor camera mirrors native X, whereas the Web slider increases to the right.
internal fun PickupSession.slide(across:Float?=null,height:Float?=null):Boolean {
    if(dragging || across?.isFinite()==false || height?.isFinite()==false)return false
    return move(across?.let {-hundredth(it)} ?: slot.place.x,height?.let(::hundredth) ?: slot.place.y)
}

@Composable
internal fun PickupControls(session:PickupSession,play:()->Unit) {
    if(!session.active)return
    val holding=session.holding
    val place=session.slot.place
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(4.dp)){
        Label("按住学生拖动，松手放下。拖动空白处可旋转视角。",style=MaterialTheme.typography.bodySmall)
        if(holding){
            val across=hundredth(-place.x.coerceIn(-1f,1f))
            val height=hundredth(place.y.coerceIn(0f,.8f))
            StudioSliderRow("左右","%.2f".format(Locale.ROOT,across),across,
                {session.slide(across=it)},-1f..1f)
            StudioSliderRow("高度","%.2f".format(Locale.ROOT,height),height,
                {session.slide(height=it)},0f..0.8f)
        }
        Chip(if(holding)"放下" else "提起",{
            val changed=if(session.holding)session.drop() else session.resume()
            if(changed)play()
        },enabled=!session.dragging,modifier=Modifier.fillMaxWidth())
    }
}
