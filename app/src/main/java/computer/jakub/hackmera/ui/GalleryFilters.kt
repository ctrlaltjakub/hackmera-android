package computer.jakub.hackmera.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow

@Composable internal fun GalleryFilters(
    favorites:Boolean,toggleFavorites:()->Unit,
    checking:Boolean, newCount:Int?,newOnly:Boolean,toggleNew:()->Unit,
    tags:Map<String,GalleryTags>?,look:String,selectLook:(String)->Unit,
    camera:String,selectCamera:(String)->Unit
) {
    val looks=remember(tags) { tags.orEmpty().values.mapNotNull { it.look }.distinct().sorted() }
    val cameras=remember(tags) { tags.orEmpty().values.mapNotNull { it.model }.distinct().sorted() }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement=Arrangement.spacedBy(6.dp),verticalAlignment=Alignment.CenterVertically) {
        FilterChip(selected=favorites,onClick=toggleFavorites,label={Text("Favorites")},
            leadingIcon={Glyph(if(favorites)Mark.Starred else Mark.Star,size=17)})
        if(newCount!=null || newOnly || checking)
            FilterChip(selected=newOnly,enabled=!checking || newOnly,onClick=toggleNew,
                label={Text(if(newCount==null)"New" else "New · $newCount")})
        if(look.isNotBlank() || looks.isNotEmpty())
            TagMenu("Look","Filter by look",looks,look,selectLook)
        if(camera.isNotBlank() || cameras.isNotEmpty())
            TagMenu("Camera model","Filter by camera",cameras,camera,selectCamera)
    }
}

@Composable private fun TagMenu(
    label:String,title:String,options:List<String>,selected:String,choose:(String)->Unit
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val current=if(label=="Look")selected.substringAfter(" · ") else selected
    FilterChip(selected.isNotEmpty(),{open=true},label={
        Text(current.ifEmpty {label},Modifier.widthIn(max=190.dp),maxLines=1,overflow=TextOverflow.Ellipsis)
    },
        trailingIcon={Glyph(Mark.Down,title,size=16)})
    if(!open)return
    AlertDialog(onDismissRequest={open=false},title={Title(title)},text={
        LazyColumn(Modifier.fillMaxWidth().heightIn(max=440.dp).selectableGroup()) {
            items(listOf("")+options) { value ->
                Row(Modifier.fillMaxWidth().selectable(selected==value,role=Role.RadioButton) {
                    choose(value)
                    open=false
                }.heightIn(min=52.dp),horizontalArrangement=Arrangement.spacedBy(12.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    RadioButton(selected==value,null)
                    Text(value.ifBlank { "All" })
                }
            }
        }
    },confirmButton={TextButton(onClick={open=false}){Text("Cancel")}})
}
