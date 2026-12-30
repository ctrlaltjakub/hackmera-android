package computer.jakub.hackmera.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import computer.jakub.hackmera.film.dials

/** Render the shot's own values. The phone copy of this simulation may have
 * changed since the photo was made. Never substitute values from the library. */
@Composable internal fun RecordedAdjustments(values:List<Int>) {
    if(values.size!=dials.size || dials.indices.any { values[it] !in dials[it].min..dials[it].max }) return
    val adjusted=remember(values) { dials.indices.filter { values[it]!=dials[it].initial } }
    if(adjusted.isEmpty()) {
        Copy("All recorded adjustments are at their defaults.")
        return
    }
    var expanded by rememberSaveable(values) { mutableStateOf(false) }
    OutlinedButton(onClick={expanded=!expanded},modifier=Modifier.fillMaxWidth().semantics {
        stateDescription=if(expanded)"Expanded" else "Collapsed"
    }) {
        Text("Recorded adjustments · ${adjusted.size}",Modifier.weight(1f))
        Glyph(if(expanded) Mark.Down else Mark.Right,size=18)
    }
    if(expanded) for(i in adjusted) {
        val dial=dials[i]
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants=true){},
            horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically) {
            Text(dial.label,Modifier.weight(1f))
            Text(dial.display(values[i]),fontWeight=FontWeight.Bold,color=MaterialTheme.colorScheme.secondary)
        }
    }
}
