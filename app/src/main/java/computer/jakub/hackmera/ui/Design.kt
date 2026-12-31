package computer.jakub.hackmera.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import android.text.format.Formatter
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import android.content.Context
import android.app.Activity

// Simply 9 by Obsidiportal. Contrast pairs use ink on cream, mint or yellow, and cream on berry or plum.
val Ink = Color(0xff432547)
val Paper = Color(0xfffff2c4)
val Gold = Color(0xfff7c233)
val Orange = Color(0xffe66d19)
val Berry = Color(0xffbd0463)
val Plum = Color(0xff691d8c)
val Blue = Color(0xff4c89ee)
val Mint = Color(0xff66ff9d)
val Lilac = Color(0xff908cc7)

private val scheme=lightColorScheme(
    primary=Plum,onPrimary=Paper,primaryContainer=Gold,onPrimaryContainer=Ink,
    secondary=Plum,onSecondary=Paper,secondaryContainer=Gold,onSecondaryContainer=Ink,
    tertiary=Plum,onTertiary=Paper,tertiaryContainer=Mint,onTertiaryContainer=Ink,
    background=Paper,onBackground=Ink,surface=Paper,onSurface=Ink,
    surfaceVariant=Gold,onSurfaceVariant=Ink,outline=Ink,outlineVariant=Lilac,
    surfaceContainer=Paper,surfaceContainerHighest=Paper,surfaceContainerHigh=Paper,
    surfaceContainerLowest=Paper,surfaceContainerLow=Paper,surfaceDim=Paper,surfaceBright=Paper,
    inverseSurface=Ink,inverseOnSurface=Paper,inversePrimary=Gold,surfaceTint=Paper,
    error=Berry,onError=Paper,errorContainer=Berry,onErrorContainer=Paper,scrim=Ink
)
private val night=darkColorScheme(
    primary=Gold,onPrimary=Ink,primaryContainer=Gold,onPrimaryContainer=Ink,
    secondary=Mint,onSecondary=Ink,secondaryContainer=Gold,onSecondaryContainer=Ink,
    tertiary=Gold,onTertiary=Ink,tertiaryContainer=Mint,onTertiaryContainer=Ink,
    background=Ink,onBackground=Paper,surface=Ink,onSurface=Paper,
    surfaceVariant=Plum,onSurfaceVariant=Paper,outline=Lilac,outlineVariant=Lilac.copy(.55f),
    surfaceContainer=Ink,surfaceContainerHighest=Ink,surfaceContainerHigh=Ink,
    surfaceContainerLowest=Ink,surfaceContainerLow=Ink,surfaceDim=Ink,surfaceBright=Ink,
    inverseSurface=Paper,inverseOnSurface=Ink,inversePrimary=Plum,surfaceTint=Ink,
    error=Gold,onError=Ink,errorContainer=Berry,onErrorContainer=Paper,scrim=Ink
)

internal enum class Appearance { System, Light, Dark }
private val LocalAppearance=staticCompositionLocalOf { Appearance.System to { _:Appearance -> } }
@Composable internal fun AppearancePicker() {
    val (choice,change)=LocalAppearance.current
    Title("Appearance")
    Options(Appearance.entries.map { it.name },choice.ordinal) { change(Appearance.entries[it]) }
}

@Composable fun Theme(content: @Composable ()->Unit) {
    val context=LocalContext.current
    val prefs=remember(context) { context.getSharedPreferences("appearance",Context.MODE_PRIVATE) }
    var mode by remember(prefs) { mutableStateOf(Appearance.entries.firstOrNull {
        it.name==prefs.getString("mode",null)
    } ?: Appearance.System) }
    val dark=mode==Appearance.Dark || (mode==Appearance.System && isSystemInDarkTheme())
    val view=LocalView.current
    DisposableEffect(dark,view) {
        (view.context as? Activity)?.window?.let { window ->
            WindowCompat.getInsetsController(window,view).apply {
                isAppearanceLightStatusBars=!dark
                isAppearanceLightNavigationBars=!dark
            }
        }
        onDispose {}
    }
    val change=remember(prefs) { { choice:Appearance ->
        mode=choice
        prefs.edit().putString("mode",choice.name).apply()
    } }
    val colors=if(dark) night else scheme
    CompositionLocalProvider(LocalAppearance provides (mode to change),LocalContentColor provides colors.onSurface) {
        MaterialTheme(colorScheme=colors,content=content)
    }
}

enum class Mark(val data: String) {
    Mail("M2 5H22V19H2ZM2 5L12 13L22 5"),
    Star("M12 2L15.1 8.6L22 9.5L17 14.5L18.3 21.5L12 18L5.7 21.5L7 14.5L2 9.5L8.9 8.6Z"),
    Starred("M12 2L15.1 8.6L22 9.5L17 14.5L18.3 21.5L12 18L5.7 21.5L7 14.5L2 9.5L8.9 8.6Z"),
    Share("M8 11L16 6M8 13L16 18M8 12A3 3 0 1 1 2 12A3 3 0 1 1 8 12M22 5A3 3 0 1 1 16 5A3 3 0 1 1 22 5M22 19A3 3 0 1 1 16 19A3 3 0 1 1 22 19"),
    Hidden("M3 3L21 21M3 10L1 12Q6 20 14 19M7 6Q16 2 23 12L19 16M10 10Q8 16 14 14"),
    Heart("M12 21L3 12C-2 5 7 0 12 7C17 0 26 5 21 12Z"),
    Book("M2 5Q7 3 12 6Q17 3 22 5V20Q17 18 12 21Q7 18 2 20ZM12 6V21"),
    Search("M17 10A7 7 0 1 1 3 10A7 7 0 1 1 17 10M15 15L21 21"),
    Expand("M4 10V4H10M14 4H20V10M20 14V20H14M10 20H4V14"),
    Collapse("M10 4V10H4M14 4V10H20M14 20V14H20M4 14H10V20"),
    Calendar("M4 5H20V21H4ZM4 10H20M8 3V7M16 3V7M8 14H10M14 14H16M8 17H10"),
    Clock("M22 12A10 10 0 1 1 2 12A10 10 0 1 1 22 12M12 6V12L16 15"),
    Camera("M3 6H7L9 3H15L17 6H21Q22 6 22 7V19Q22 20 21 20H3Q2 20 2 19V7Q2 6 3 6Z M16 13A4 4 0 1 1 8 13A4 4 0 1 1 16 13 M19 9H19.2"),
    Photos("M4 3H20Q21 3 21 4V20Q21 21 20 21H4Q3 21 3 20V4Q3 3 4 3Z M3 17L9 11L13 15L16 12L21 17 M17 8A1.5 1.5 0 1 1 14 8A1.5 1.5 0 1 1 17 8"),
    Film("M3 3H21V21H3Z M7 3V21M17 3V21M7 12H17M3 8H7M3 16H7M17 8H21M17 16H21"),
    Tune("M3 6H8M12 6H21M3 12H14M18 12H21M3 18H6M10 18H21 M8 4H12V8H8ZM14 10H18V14H14ZM6 16H10V20H6Z"),
    Usb("M9 2V7M15 2V7M6 7H18V11Q18 15 14 15H10Q6 15 6 11ZM12 15V22"),
    Check("M4 12L10 18L20 6"), Arrow("M4 12H20M14 6L20 12L14 18"),
    SortDown("M5 5H15M5 10H12M5 15H9M18 5V20M14 16L18 20L22 16"),
    SortUp("M5 5H9M5 10H12M5 15H15M18 20V4M14 8L18 4L22 8"),
    Down("M6 9L12 15L18 9"), Right("M10 6L16 12L10 18"), Back("M20 12H4M10 6L4 12L10 18"),
    Save("M12 3V15M7 10L12 15L17 10M4 15V20H20V15"), Plus("M12 4V20M4 12H20"),
    Refresh("M20 5V11H14M20 10A8 8 0 1 0 19 16"),
    Warning("M12 3L22 21H2ZM12 9V14M12 17V17.3"),
    Upload("M12 16V4M7 9L12 4L17 9M4 15V20H20V15"),
    Trash("M3 6H21M9 6V3H15V6M5 6L7 21H17L19 6M10 10V17M14 10V17"),
    Copy("M9 8H21V21H9ZM15 5V3H3V15H6"),
    Edit("M3 21L4 16L17 3L21 7L8 20ZM14 6L18 10"),
    Undo("M9 5L3 11L9 17M3 11H15Q21 11 21 18"),
    Redo("M15 5L21 11L15 17M21 11H9Q3 11 3 18"),
    Rotate("M5 12V6H11M5 6A9 9 0 1 1 4 17M8 15H15V9H8Z"),
    Erase("M3 14L14 3L22 11L12 21H10ZM9 8L17 16M12 21H22"),
    Fill("M3 12L12 3L21 12L12 21ZM3 12H21M5 3L12 10M21 16V19"),
    Pick("M4 17L16 5L19 8L7 20L3 21ZM13 5L19 11M16 5L19 2L22 5L19 8"),
    Pan("M12 2V22M2 12H22M8 6L12 2L16 6M8 18L12 22L16 18M6 8L2 12L6 16M18 8L22 12L18 16"),
    Play("M6 3L21 12L6 21Z"),
    Close("M5 5L19 19M5 19L19 5"),
    Info("M22 12A10 10 0 1 1 2 12A10 10 0 1 1 22 12M12 11V17M12 7V7.25"),
    Dot("M12 10V14")
}
@Composable fun Glyph(mark: Mark, label: String?=null, tint: Color=LocalContentColor.current, size: Int=22) {
    val path=remember(mark){ PathParser().parsePathString(mark.data).toPath() }
    Canvas(Modifier.size(size.dp).then(if(label==null) Modifier else Modifier.semantics { contentDescription=label })) {
        scale(this.size.width/24f, this.size.height/24f,androidx.compose.ui.geometry.Offset.Zero) {
            if(mark==Mark.Starred) drawPath(path,tint)
            drawPath(path,tint,style=Stroke(width=1.9f,cap=StrokeCap.Round,join=StrokeJoin.Round))
        }
    }
}
@Composable fun GlyphButton(mark:Mark,label:String,enabled:Boolean=true,click:()->Unit) {
    IconButton(onClick=click,enabled=enabled) { Glyph(mark,label) }
}

@Composable fun SmallLabel(value:String, color:Color=LocalContentColor.current) {
    Text(value.uppercase(),color=color,fontSize=11.sp,fontWeight=FontWeight.Bold,
        fontFamily=FontFamily.Monospace,letterSpacing=1.15.sp,lineHeight=16.sp)
}
@Composable fun Headline(value:String) {
    Text(value,fontSize=29.sp,letterSpacing=(-1).sp,fontWeight=FontWeight.ExtraBold,lineHeight=34.sp)
}
@Composable fun Title(value:String) {
    Text(value,fontWeight=FontWeight.Bold,fontSize=19.sp,lineHeight=24.sp,letterSpacing=(-0.35).sp)
}
@Composable fun Copy(value:String, modifier:Modifier=Modifier) {
    Text(value,modifier,fontSize=15.sp,lineHeight=21.sp)
}
@Composable fun Panel(modifier: Modifier=Modifier, background:Color=MaterialTheme.colorScheme.surface,content:@Composable ColumnScope.()->Unit) {
    val fg = if(background==Ink || background==Plum || background==Berry) Paper else Ink
    val same=background==MaterialTheme.colorScheme.surface
    val fill=if(same && background==Ink) Paper.copy(.045f).compositeOver(Ink) else background
    Surface(modifier.fillMaxWidth(),color=fill,contentColor=fg,shape=RoundedCornerShape(22.dp),
        border=if(same) BorderStroke(1.dp,fg.copy(alpha=.25f)) else null) {
        MaterialTheme(colorScheme=if(fg==Ink) scheme else night) {
            Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp),content=content)
        }
    }
}

@Composable internal fun QuietButton(onClick:()->Unit,modifier:Modifier=Modifier,enabled:Boolean=true,
    contentPadding:PaddingValues=PaddingValues(horizontal=14.dp,vertical=10.dp),
    content:@Composable RowScope.()->Unit) {
    val ink=LocalContentColor.current
    FilledTonalButton(onClick,modifier.heightIn(min=46.dp),enabled,shape=RoundedCornerShape(14.dp),
        colors=ButtonDefaults.filledTonalButtonColors(containerColor=ink.copy(.095f),contentColor=ink),
        contentPadding=contentPadding,content=content)
}
@Composable fun Action(label:String,mark:Mark=Mark.Arrow,enabled:Boolean=true,fill:Color=MaterialTheme.colorScheme.primary,click:()->Unit) {
    val button=if(fill==Ink && MaterialTheme.colorScheme.surface==Ink) Paper else fill
    val fg = if(button==Ink || fill==Plum || fill==Berry) Paper else Ink
    Button(onClick=click,enabled=enabled,modifier=Modifier.fillMaxWidth().heightIn(min=54.dp),
        colors=ButtonDefaults.buttonColors(containerColor=button,contentColor=fg),
        shape=RoundedCornerShape(16.dp),contentPadding=PaddingValues(horizontal=16.dp,vertical=13.dp)) {
        Glyph(mark);Spacer(Modifier.width(10.dp));Text(label,fontSize=16.sp,fontWeight=FontWeight.Bold)
    }
}
@Composable fun LineAction(mark:Mark,label:String,hint:String?=null,click:()->Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick=click).heightIn(min=50.dp).padding(vertical=4.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
        Glyph(mark)
        Column(Modifier.weight(1f)) {
            Text(label,fontWeight=FontWeight.SemiBold)
            if(hint!=null) Text(hint,fontSize=13.sp,lineHeight=18.sp)
        }
        Glyph(Mark.Right,size=18)
    }
}
@Composable fun sizeLabel(bytes: Long): String = Formatter.formatShortFileSize(LocalContext.current,bytes)
@Composable fun Choice(label:String,hint:String?=null,value:Boolean,enabled:Boolean=true,set:(Boolean)->Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value,enabled,role=Role.Switch,onValueChange=set).heightIn(min=52.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(label,fontWeight=FontWeight.SemiBold)
            if(hint!=null) Text(hint,fontSize=13.sp,lineHeight=18.sp)
        }
        Switch(value,onCheckedChange=null,enabled=enabled)
    }
}
@Composable fun Options(labels:List<String>,selected:Int, onPick:(Int)->Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        labels.forEachIndexed { index,item ->
            SegmentedButton(selected=index==selected,onClick={ onPick(index) },
                shape=SegmentedButtonDefaults.itemShape(index,labels.size),icon={},
                colors=SegmentedButtonDefaults.colors(activeContainerColor=MaterialTheme.colorScheme.onSurface,activeContentColor=MaterialTheme.colorScheme.surface)) { Text(item) }
        }
    }
}
@Composable internal fun ConnectionProgress(label:String) {
    Row(Modifier.semantics(mergeDescendants=true) { liveRegion=LiveRegionMode.Polite },
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(Modifier.size(22.dp),color=LocalContentColor.current,strokeWidth=3.dp)
        Copy(label)
    }
}

@Composable fun Page(scrollKey:Any?=Unit,content: @Composable ColumnScope.()->Unit) {
    val scroll=key(scrollKey) { rememberScrollState() }
    Box(Modifier.fillMaxSize(),contentAlignment=Alignment.TopCenter) {
        Column(Modifier.widthIn(max=680.dp).fillMaxHeight().verticalScroll(scroll).padding(18.dp,12.dp,18.dp,28.dp),
            verticalArrangement=Arrangement.spacedBy(16.dp),content=content)
    }
}
