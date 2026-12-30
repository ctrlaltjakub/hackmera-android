package computer.jakub.hackmera.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import computer.jakub.hackmera.film.Dial
import java.util.Locale

internal fun Dial.display(step:Int):String=when(key) {
    "size" -> listOf("Fine","Soft","Bold","Coarse")[step-1]
    "exposure" -> String.format(Locale.ROOT,"%.2f EV",step/3f)
    "lightHue","shadowHue" -> "${step*15}°"
    else -> step.toString()
}

/** One edit, one Undo. Enter the same integer steps that the camera stores.
 * Negative values remain accessible on keyboards without a minus key. */
@Composable internal fun ExactAdjustment(d:Dial,value:Int,finish:(Int?)->Unit) {
    var text by rememberSaveable(d.key,value,stateSaver=TextFieldValue.Saver) {
        val initial=value.toString()
        mutableStateOf(TextFieldValue(initial,TextRange(0,initial.length)))
    }
    val field=remember { FocusRequester() }
    val step=text.text.replace('−','-').trim().toIntOrNull()?.takeIf { it in d.min..d.max }
    val range="${d.min} to ${d.max}"
    val label=when(d.key) {
        "exposure" -> "Steps of ⅓ EV"
        "lightHue","shadowHue" -> "Steps of 15°"
        "size" -> "Grain size from 1 to 4"
        else -> "Value"
    }
    fun applyValue() { if(step!=null) finish(step) }
    fun enter(next:Int) {
        val s=next.toString()
        text=TextFieldValue(s,TextRange(s.length))
    }
    AlertDialog(
        onDismissRequest={finish(null)},
        title={Title(d.label)},
        text={
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(text,{text=it},label={Text(label)},singleLine=true,
                    modifier=Modifier.fillMaxWidth().focusRequester(field).onPreviewKeyEvent {
                        if(it.type==KeyEventType.KeyDown && it.key==Key.Escape) {finish(null);true}
                        else false
                    },
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number,imeAction=ImeAction.Done),
                    keyboardActions=KeyboardActions(onDone={applyValue()}),
                    isError=step==null,
                    supportingText={
                        Text(when {
                            step==null -> "Enter a whole number from $range."
                            step.toString()!=d.display(step) -> "${d.display(step)}  ·  $range"
                            else -> range
                        })
                    }
                )
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
                    TextButton(onClick={step?.let {enter(it-1)}},enabled=step!=null && step>d.min,
                        modifier=Modifier.semantics { contentDescription="Decrease by one" }) { Text("−1") }
                    if(d.min<0) TextButton(onClick={step?.let {enter(-it)}},
                        enabled=step!=null && step!=0 && -step in d.min..d.max,
                        modifier=Modifier.semantics { contentDescription="Change sign" }) { Text("±") }
                    TextButton(onClick={step?.let {enter(it+1)}},enabled=step!=null && step<d.max,
                        modifier=Modifier.semantics { contentDescription="Increase by one" }) { Text("+1") }
                }
            }
        },
        dismissButton={TextButton(onClick={finish(null)}) {Text("Cancel")}},
        confirmButton={TextButton(enabled=step!=null,onClick={applyValue()}) {Text("Apply")}}
    )
    LaunchedEffect(field) { field.requestFocus() }
}
