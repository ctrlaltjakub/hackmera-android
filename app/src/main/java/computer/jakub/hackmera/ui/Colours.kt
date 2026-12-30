package computer.jakub.hackmera.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import computer.jakub.hackmera.Hub
import computer.jakub.hackmera.camera.prefix
import computer.jakub.hackmera.film.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private fun hsv(c:Int) = FloatArray(3).also { android.graphics.Color.colorToHSV(c,it) }

@Composable fun ColorPicker(initial: Int, dismiss:()->Unit, done:(Int)->Unit) {
    val start=remember(initial){ hsv(initial) }
    var hue by rememberSaveable { mutableFloatStateOf(start[0]) }
    var sat by rememberSaveable { mutableFloatStateOf(start[1]) }
    var light by rememberSaveable { mutableFloatStateOf(start[2]) }
    var hex by rememberSaveable { mutableStateOf(initial.rgbHex().drop(1).uppercase()) }
    var sliders by rememberSaveable { mutableStateOf(false) }
    val color = Color.hsv(hue,sat,light).toArgb()
    fun update(c:Int) {
        val v=hsv(c)
        if(v[1]!=0f) hue=v[0]
        sat=v[1]
        light=v[2]
    }
    fun write() { hex=Color.hsv(hue,sat,light).toArgb().rgbHex().drop(1).uppercase() }
    fun shift(ds:Float,dv:Float):Boolean {
        sat=(sat+ds).coerceIn(0f,1f)
        light=(light+dv).coerceIn(0f,1f)
        write()
        return true
    }
    Dialog(onDismissRequest=dismiss) {
        Panel(Modifier.verticalScroll(rememberScrollState())) {
            Title("Pick a colour")
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                Swatch(color,48)
                OutlinedTextField(hex,{ v ->
                    val clean=v.trim().removePrefix("#").uppercase()
                    if(clean.length<=6 && clean.all { it in "0123456789ABCDEF" }) {
                        hex=clean
                        if(clean.length==6) update(parseRgb("#"+clean))
                    }
                },label={Text("Hex")},prefix={Text("#")},singleLine=true,modifier=Modifier.weight(1f))
            }
            Options(listOf("Spectrum","RGB"),if(sliders)1 else 0) { sliders=it==1 }
            if(sliders) {
                listOf("Red","Green","Blue").forEachIndexed { index,name ->
                    val shift=16-index*8
                    val v=color ushr shift and 255
                    Text("$name · $v",Modifier.clearAndSetSemantics {})
                    Slider(v.toFloat(),{ n ->
                        update(color and (255 shl shift).inv() or (n.roundToInt() shl shift))
                        write()
                    },valueRange=0f..255f,modifier=Modifier.semantics {
                        contentDescription=name
                        stateDescription="$v of 255"
                    })
                }
            } else {
                Canvas(Modifier.fillMaxWidth().aspectRatio(1.45f).semantics {
                    contentDescription="Saturation and brightness"
                    stateDescription="${(sat*100).roundToInt()}% saturation, ${(light*100).roundToInt()}% brightness"
                    customActions=buildList {
                        if(sat<1f) add(CustomAccessibilityAction("Increase saturation") { shift(.05f,0f) })
                        if(sat>0f) add(CustomAccessibilityAction("Decrease saturation") { shift(-.05f,0f) })
                        if(light<1f) add(CustomAccessibilityAction("Increase brightness") { shift(0f,.05f) })
                        if(light>0f) add(CustomAccessibilityAction("Decrease brightness") { shift(0f,-.05f) })
                    }
                }
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            fun select(p:Offset) {
                                sat=(p.x/size.width).coerceIn(0f,1f)
                                light=1f-(p.y/size.height).coerceIn(0f,1f)
                                write()
                            }
                            select(awaitFirstDown().position)
                            do {
                                val event=awaitPointerEvent()
                                select(event.changes.first().position)
                                event.changes.forEach { it.consume() }
                            } while(event.changes.any { it.pressed })
                        }
                    }) {
                    drawRect(Brush.horizontalGradient(listOf(Color.White,Color.hsv(hue,1f,1f))))
                    drawRect(Brush.verticalGradient(listOf(Color.Transparent,Color.Black)))
                    val xy=Offset(sat*size.width,(1-light)*size.height)
                    drawCircle(Ink,9.dp.toPx(),xy,style=Stroke(5.dp.toPx()))
                    drawCircle(Paper,9.dp.toPx(),xy,style=Stroke(2.dp.toPx()))
                }
                Box(contentAlignment=Alignment.Center) {
                    Box(Modifier.fillMaxWidth().height(16.dp).background(Brush.horizontalGradient(
                        (0..6).map { Color.hsv(it*60f,1f,1f) }),RoundedCornerShape(8.dp)))
                    Slider(hue,{hue=it;write()},valueRange=0f..360f,
                        modifier=Modifier.semantics { contentDescription="Hue";stateDescription="${hue.roundToInt()} degrees" },
                        colors=SliderDefaults.colors(activeTrackColor=Color.Transparent,inactiveTrackColor=Color.Transparent,thumbColor=Ink))
                }
            }
            Action("Use colour",Mark.Check,hex.length==6) { done(parseRgb("#"+hex)) }
        }
    }
}

private fun importPalette(input:ByteArray): Palette {
    require(input.size<=1_048_576)
    if(input.size<4 || input[0]!=0x89.toByte() || input[1]!=0x50.toByte() ||
        input[2]!=0x4e.toByte() || input[3]!=0x47.toByte()) return Palette.parse(input.decodeToString())
    val opts=BitmapFactory.Options().apply { inJustDecodeBounds=true }
    BitmapFactory.decodeByteArray(input,0,input.size,opts)
    require(opts.outWidth in 1..4096 && opts.outHeight in 1..4096 && opts.outWidth*opts.outHeight<=1_048_576)
    val image=requireNotNull(BitmapFactory.decodeByteArray(input,0,input.size))
    try {
        val swatches=linkedSetOf<Int>()
        val row=IntArray(image.width)
        for(y in 0 until image.height) {
            image.getPixels(row,0,row.size,0,y,row.size,1)
            for(c in row) {
                if(c ushr 24 !=0) swatches.add(c or -0x1000000)
                require(swatches.size<=256)
            }
        }
        return Palette("Imported",swatches.toList())
    } finally { image.recycle() }
}

@Composable fun PaletteManager(hub: Hub,index:Int,dismiss:()->Unit,choose:(Int)->Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var edit by rememberSaveable { mutableIntStateOf(-2) }
    var name by rememberSaveable { mutableStateOf("") }
    var colors by rememberSaveable { mutableStateOf<List<Int>>(arrayListOf()) }
    var error by rememberSaveable { mutableStateOf("") }
    var importing by remember { mutableStateOf(false) }
    val choices=hub.palettes+hub.builtins
    fun start(p: Palette,i:Int,copy:Boolean=false) {
        name=if(i<0) paletteTitle(p.title,choices,copy) else p.title
        colors=ArrayList(p.colors)
        error=""
        edit=i
    }
    val pick=rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if(uri!=null) scope.launch {
            importing=true
            error=""
            try {
                val p=withContext(Dispatchers.IO) {
                    val bytes=checkNotNull(context.contentResolver.openInputStream(uri)).use { it.prefix(1_048_577) }
                    importPalette(bytes)
                }
                start(p,-1)
            } catch(e:CancellationException) {
                throw e
            } catch(_:Exception) {
                error="Choose a HEX, GPL, PAL, Lospec JSON or PNG file up to 1 MB with 1–256 colours."
            } finally { importing=false }
        }
    }
    if(edit!=-2) {
        PaletteEditor(Palette(name,colors),choices,edit,{edit=-2},save={ palette ->
            val at=if(edit==-1) hub.palettes.size else edit
            hub.savePalette(palette,edit)
            choose(hub.builtins.size+at)
        },delete={
            val deleted=hub.builtins.size+edit
            hub.savePalette(null,edit)
            choose(when { index==deleted -> 0; index>deleted -> index-1; else -> index })
        })
        return
    }
    Dialog(onDismissRequest=dismiss) {
        Surface(color=MaterialTheme.colorScheme.surface,shape=RoundedCornerShape(22.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Title("Palettes") }
                    GlyphButton(Mark.Upload,"Import palette",!importing) {
                        runCatching { pick.launch(arrayOf("*/*")) }
                            .onFailure { error="Android couldn’t open the file picker. Check that the Files app is enabled." }
                    }
                    GlyphButton(Mark.Plus,"Create palette",!importing) { start(Palette("New palette",listOf(Ink.toArgb())),-1) }
                    GlyphButton(Mark.Close,"Close palettes",click=dismiss)
                }
                if(error!="") Text(error,color=MaterialTheme.colorScheme.error)
                if(importing) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Copy("Reading colours…",Modifier.semantics { liveRegion=LiveRegionMode.Polite })
                    return@Column
                }
                val selectedRow=if(index<hub.builtins.size) index+hub.palettes.size else index-hub.builtins.size
                val list=rememberLazyListState(initialFirstVisibleItemIndex=selectedRow.coerceIn(0,choices.lastIndex))
                LazyColumn(Modifier.weight(1f,fill=false),state=list) {
                    itemsIndexed(choices) { pos,p ->
                        val choice=if (p.builtin) pos-hub.palettes.size else pos+hub.builtins.size
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).heightIn(min=48.dp)
                                .semantics { selected=choice==index }
                                .clickable(role=Role.RadioButton) { choose(choice) }.padding(vertical=11.dp)) {
                                Row(verticalAlignment=Alignment.CenterVertically) {
                                    Text(p.title,Modifier.weight(1f),color=if(choice==index) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                                    if(choice==index) Glyph(Mark.Check,tint=MaterialTheme.colorScheme.primary,size=18)
                                }
                                if(p.author.isNotBlank()) Text(p.author,fontSize=12.sp,lineHeight=15.sp)
                                Row(Modifier.fillMaxWidth().padding(top=6.dp)) {
                                    p.colors.take(15).forEach {
                                        Box(Modifier.height(15.dp).weight(1f).background(Color(it)))
                                    }
                                }
                            }
                            if(!p.builtin) GlyphButton(Mark.Edit,"Edit "+p.title) {start(p,pos)}
                            GlyphButton(Mark.Copy,"Duplicate "+p.title) {start(p,-1,copy=true)}
                        }
                        HorizontalDivider(color=LocalContentColor.current.copy(alpha=.18f))
                    }
                }
            }
        }
    }
}
