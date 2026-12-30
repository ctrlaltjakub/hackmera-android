package computer.jakub.hackmera.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as BitmapCanvas
import android.graphics.Paint as BitmapPaint
import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import computer.jakub.hackmera.Hub
import computer.jakub.hackmera.film.*
import computer.jakub.hackmera.camera.iconForCard
import computer.jakub.hackmera.camera.prefix
import kotlin.math.*

@Composable fun Tile(pixels:List<Int>,size:Int=48) {
    Canvas(Modifier.size(size.dp).clip(RoundedCornerShape(9.dp)).background(Gold.copy(.28f))) {
        val cell=this.size.width/16
        pixels.forEachIndexed { index,c ->
            if(c!=0) drawRect(Color(c),Offset(index%16*cell,index/16*cell),Size(cell+.3f,cell+.3f))
        }
    }
}

private fun readImage(data:ByteArray): Bitmap {
    val size=BitmapFactory.Options().apply { inJustDecodeBounds=true }
    BitmapFactory.decodeByteArray(data,0,data.size,size)
    require(size.outWidth>0 && size.outHeight>0 && size.outWidth.toLong()*size.outHeight<=40_000_000) {
        "Choose an image up to 40 megapixels."
    }
    val opts=BitmapFactory.Options().apply {
        inSampleSize=(max(size.outWidth,size.outHeight)/1024).coerceAtLeast(1)
    }
    return requireNotNull(BitmapFactory.decodeByteArray(data,0,data.size,opts)) { "Choose a PNG or JPEG icon." }
}

/** Match the web editor's centred cover crop, including half-pixel offsets
 * for odd dimensions. Apply the opacity threshold after resampling. */
internal fun importIcon(data:ByteArray):List<Int> {
    val source=readImage(data)
    val icon=Bitmap.createBitmap(16,16,Bitmap.Config.ARGB_8888)
    try {
        val scale=16f/minOf(source.width,source.height)
        val left=(16-source.width*scale)/2
        val top=(16-source.height*scale)/2
        val bounds=RectF(left,top,16-left,16-top)
        BitmapCanvas(icon).drawBitmap(source,null,bounds,BitmapPaint(BitmapPaint.FILTER_BITMAP_FLAG))
        return List(256) { i ->
            val p=icon.getPixel(i%16,i/16)
            if(p ushr 24 < 120) 0 else p or -0x1000000
        }
    } finally {
        icon.recycle()
        source.recycle()
    }
}

@Composable fun EditorBar(title:String, close:()->Unit, saveLabel:String, enabled:Boolean=true, done:()->Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal=6.dp).heightIn(min=56.dp),
        verticalAlignment=Alignment.CenterVertically) {
        GlyphButton(Mark.Back,"Back",click=close)
        Column(Modifier.weight(1f)){Title(title)}
        QuietButton(onClick=done,enabled=enabled) { Text(saveLabel) }
    }
}

@Composable fun IconEditor(hub: Hub, simulation: Simulation, cancel:()->Unit, done:(Simulation)->Unit) {
    var pixels by rememberSaveable { mutableStateOf<List<Int>>(ArrayList(simulation.icon)) }
    val undo=rememberEditHistory(256)
    val redo=rememberEditHistory(256)
    var mode by rememberSaveable { mutableStateOf(PixelTool.PEN) }
    var color by rememberSaveable { mutableIntStateOf(Ink.toArgb()) }
    var paletteIndex by rememberSaveable { mutableIntStateOf(0) }
    val palettes=hub.builtins+hub.palettes
    val current=palettes.getOrElse(paletteIndex){ palettes.first() }
    var menu by rememberSaveable { mutableStateOf(false) }
    var discard by rememberSaveable { mutableStateOf(false) }
    var picker by rememberSaveable { mutableStateOf(false) }
    val context=LocalContext.current
    // The canvas uses fractions of its side, so the view still fits when
    // width and height swap. Never restore a partly drawn stroke.
    val view=rememberSaveable(saver=Saver<PixelView,FloatArray>(
        save={ floatArrayOf(it.scale,it.origin.x,it.origin.y) },
        restore={ v -> PixelView().apply { transform(v[0],pan=Offset(v[1],v[2])) } }
    )) { PixelView() }
    fun replace(new:List<Int>) {
        if(pixels==new) return
        if(undo.size>=128) undo.removeAt(0)
        undo.add(pixels)
        redo.clear()
        pixels=ArrayList(new)
    }
    fun history(back:Boolean) {
        val from=if(back) undo else redo
        if(from.isEmpty() || view.preview!=null) return
        (if(back) redo else undo).add(pixels)
        pixels=ArrayList(from.removeAt(from.lastIndex))
    }
    fun exit() { if(pixels!=simulation.icon) discard=true else cancel() }
    val importer=rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if(uri!=null) hub.runTask("Reading icon", {
            val data=requireNotNull(context.contentResolver.openInputStream(uri)).use { it.prefix(12*1024*1024+1) }
            require(data.size<=12*1024*1024) { "Choose a smaller image." }
            importIcon(data)
        }) { replace(it) }
    }
    BackHandler { exit() }
    if(discard) AlertDialog(onDismissRequest={discard=false},title={Title("Discard icon changes?")},
        text={Copy("The icon will stay as it was before you opened the editor.")},
        confirmButton={TextButton(onClick=cancel) { Text("Discard") }},
        dismissButton={TextButton(onClick={discard=false}) { Text("Keep drawing") }})
    if(menu) PaletteManager(hub,paletteIndex,{menu=false}) { paletteIndex=it;menu=false }
    if(picker) ColorPicker(color,{picker=false}) { color=it;picker=false;if(mode!=PixelTool.FILL) mode=PixelTool.PEN }
    val caption=remember(simulation.name) { simulation.cameraName }
    val blank=pixels.all { it==0 }
    val fallback=remember { simulation.copy(icon=List(256){0}).iconForCard() }
    val colors=MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxSize().onPreviewKeyEvent {
        if(it.type==KeyEventType.KeyDown && it.key==Key.Z && (it.isCtrlPressed || it.isMetaPressed)) {
            history(!it.isShiftPressed)
            true
        } else false
    }) {
        val wide=maxWidth>=480.dp && maxWidth>maxHeight*1.1f
        val controlsWidth=(maxWidth*.45f).coerceIn(280.dp,420.dp)
        val availableHeight=maxHeight
        val bar:@Composable ()->Unit = {
            EditorBar("Pixel icon",::exit,"Save icon",view.preview==null) { done(simulation.copy(icon=pixels.toList())) }
        }
        val actions:@Composable ()->Unit = {
            if(wide) Text(caption.take(18),Modifier.padding(horizontal=12.dp),fontSize=13.sp,maxLines=2)
            Row(Modifier.fillMaxWidth().padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically) {
                Tile(view.preview ?: (if(blank) fallback else pixels),38)
                Spacer(Modifier.width(10.dp))
                if(wide) Spacer(Modifier.weight(1f))
                else Text(caption.take(18),Modifier.weight(1f),fontSize=13.sp,maxLines=2)
                GlyphButton(Mark.Undo,"Undo stroke",undo.isNotEmpty() && view.preview==null) { history(true) }
                GlyphButton(Mark.Redo,"Redo stroke",redo.isNotEmpty() && view.preview==null) { history(false) }
                GlyphButton(Mark.Upload,"Import icon",view.preview==null) {
                    runCatching { importer.launch(arrayOf("image/*")) }
                        .onFailure { hub.problem="Android couldn’t open the file picker. Check that the Files app is enabled." }
                }
                GlyphButton(Mark.Trash,"Clear icon",!blank && view.preview==null) { replace(List(256){0}) }
            }
        }
        Column(Modifier.fillMaxSize()) {
            val brush: @Composable ()->Unit = {
                Column(Modifier.padding(horizontal=10.dp)) {
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
                        val icons=listOf(Mark.Edit,Mark.Erase,Mark.Fill,Mark.Pick,Mark.Pan)
                        PixelTool.entries.forEachIndexed { i,t ->
                            IconButton(onClick={mode=t},modifier=Modifier.semantics { selected=mode==t },
                                colors=IconButtonDefaults.iconButtonColors(containerColor=if(mode==t) colors.onSurface else colors.surface,
                                    contentColor=if(mode==t) colors.surface else colors.onSurface)) { Glyph(icons[i],t.label) }
                        }
                    }
                    if(mode==PixelTool.PAN) ZoomTools(view)
                    else {
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                            TextButton(onClick={menu=true},modifier=Modifier.weight(1f).semantics { onClick(label="Choose palette",action=null) }) {
                                Text(current.title,maxLines=1);Glyph(Mark.Down,size=18)
                            }
                            OutlinedButton(onClick={picker=true},contentPadding=PaddingValues(horizontal=12.dp),
                                modifier=Modifier.semantics { onClick(label="Pick custom colour",action=null) }) {
                                Swatch(color,22)
                                Spacer(Modifier.width(6.dp))
                                Text(color.rgbHex().uppercase(),fontSize=13.sp)
                            }
                        }
                        LazyRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(2.dp)) {
                            itemsIndexed(current.colors) { _,c ->
                                Box(Modifier.size(48.dp).clip(CircleShape).clickable(role=Role.Button) {
                                    color=c
                                    if(mode!=PixelTool.FILL) mode=PixelTool.PEN
                                }.semantics { contentDescription=c.rgbHex();selected=c==color },contentAlignment=Alignment.Center) {
                                    Swatch(c,37,c==color)
                                }
                            }
                        }
                    }
                    val hint=when {
                        mode==PixelTool.PAN -> "Zoom in, then drag with one finger."
                        blank -> "The camera uses a standard picture for a blank icon."
                        '?' in caption -> "The camera replaces unsupported characters with ?."
                        caption.length>18 -> "The camera shows the first 18 characters."
                        else -> "Pinch to zoom or select Move."
                    }
                    Text("${mode.label}  ·  $hint",Modifier.padding(6.dp,5.dp,6.dp,10.dp),
                        fontSize=12.sp,lineHeight=16.sp)
                }
            }
            val drawing: @Composable ()->Unit = {
                PixelCanvas(pixels,mode,color,view,::replace) { picked ->
                    if(picked!=0) { color=picked;mode=PixelTool.PEN } else mode=PixelTool.ERASE
                }
            }
            if(wide) Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight()){drawing()}
                Column(Modifier.width(controlsWidth).fillMaxHeight()) {
                    bar()
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        actions()
                        brush()
                    }
                }
            } else Column {
                bar()
                actions()
                Box(Modifier.weight(1f).fillMaxWidth()){drawing()}
                Box(Modifier.heightIn(max=availableHeight*.46f).verticalScroll(rememberScrollState())) { brush() }
            }
        }
    }
}

@Composable internal fun ZoomTools(view:PixelView) {
    Column(Modifier.fillMaxWidth().heightIn(min=96.dp),verticalArrangement=Arrangement.Center) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.SpaceEvenly) {
            OutlinedButton(onClick={view.transform(.5f)},enabled=view.scale>1f,
                modifier=Modifier.sizeIn(minWidth=48.dp,minHeight=48.dp).semantics { contentDescription="Zoom out" },
                contentPadding=PaddingValues(8.dp)) { Text("−",fontSize=21.sp) }
            Text("${(view.scale*100).roundToInt()}%")
            OutlinedButton(onClick={view.transform(2f)},enabled=view.scale<8f,
                modifier=Modifier.sizeIn(minWidth=48.dp,minHeight=48.dp).semantics { contentDescription="Zoom in" },
                contentPadding=PaddingValues(8.dp)) { Text("+",fontSize=21.sp) }
        }
        TextButton(onClick={view.transform(0f)},enabled=view.scale>1f,
            modifier=Modifier.align(Alignment.CenterHorizontally)) { Text("Fit canvas") }
    }
}

@Composable fun Swatch(color:Int,diameter:Int,active:Boolean=false) {
    Box(Modifier.size(diameter.dp).background(Color(color),CircleShape)
        .border(if(active) 3.dp else 1.dp,MaterialTheme.colorScheme.onSurface,CircleShape),contentAlignment=Alignment.Center) {
        if(active) Glyph(Mark.Check,tint=if(Color(color).luminance()>.29) Ink else Paper,size=19)
    }
}
