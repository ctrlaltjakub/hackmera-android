package computer.jakub.hackmera.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.time.*
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale

@Composable internal fun GalleryDates(days:Map<LocalDate?,Int>, selected:String, change:(String)->Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    IconButton(onClick={open=true},modifier=Modifier.semantics {
        stateDescription=DateWindow.read(selected).label()
    }) {
        Glyph(Mark.Calendar,"Filter by date",if(selected.isEmpty()) LocalContentColor.current else MaterialTheme.colorScheme.primary)
    }
    if(!open)return
    DateDialog(days,selected,{ open=false }) { open=false;change(it) }
}

@Composable internal fun SelectedDay(selected:String,clear:()->Unit) {
    if(selected.isEmpty())return
    InputChip(selected=true,onClick=clear,label={Text(DateWindow.read(selected).label())},
        trailingIcon={Glyph(Mark.Close,"Clear date filter",size=18)})
}

@Composable private fun DateDialog(days:Map<LocalDate?,Int>,selected:String,close:()->Unit,change:(String)->Unit) {
    val years=remember(days) { days.keys.filterNotNull().map { it.year }.distinct().sortedDescending() }
    var end by rememberSaveable { mutableStateOf(false) }
    var code by rememberSaveable { mutableStateOf(selected) }
    val window=remember(code) { DateWindow.read(code) }
    val current=if(end) window.to else window.from
    var level by rememberSaveable { mutableIntStateOf(if(current==null)0 else if(current.month==0)1 else 2) }
    val count=remember(days,window) { days.entries.sumOf { if(window.includes(it.key)) it.value else 0 } }
    fun choose(part:DatePart) {
        code=window.choose(end,part).encode()
        level=if(part.month==0) 1 else 2
    }
    val locale=Locale.getDefault()
    val colors=MaterialTheme.colorScheme
    val landscape=androidx.compose.ui.platform.LocalConfiguration.current.orientation==
        android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val fields:@Composable ()->Unit={
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            for(side in listOf(false,true)) {
                val value=if(side)window.to else window.from
                val active=end==side && !window.unknown
                val title=if(side) "To" else "From"
                val shape=RoundedCornerShape(14.dp)
                Column(Modifier.weight(1f).clip(shape).background(if(active) Gold else colors.onSurface.copy(.08f))
                    .clickable {
                        if(window.unknown)code=""
                        end=side
                        level=if(value==null)0 else if(value.month==0)1 else 2
                    }.semantics(mergeDescendants=true) { this.selected=active }
                    .padding(12.dp,9.dp)) {
                    val fg=if(active) Ink else colors.onSurface
                    SmallLabel(title,fg)
                    Text(value?.label() ?: "Choose",fontSize=15.sp,color=fg,fontWeight=FontWeight.Bold)
                }
            }
        }
    }
    val calendar:@Composable ()->Unit={
        Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            if(days.containsKey(null)) {
                FilterChip(window.unknown,{code="undated";level=0},{Text("Date unknown")})
            }
            if(current!=null) Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                TextButton(onClick={level=0}) {Text("Years")}
                Glyph(Mark.Right,size=14)
                TextButton(onClick={choose(DatePart(current.year))}) {Text(current.year.toString())}
                if(current.month!=0) {
                    Glyph(Mark.Right,size=14)
                    TextButton(onClick={choose(current.copy(day=0))}) {
                        Text(current.start.month.getDisplayName(TextStyle.SHORT,locale))
                    }
                }
            }
            when {
                current==null || level==0 -> {
                    SmallLabel("Year")
                    ChoiceRows(years,3) { year ->
                        DateTile(year.toString(),current?.year==year,Modifier.weight(1f)) {choose(DatePart(year))}
                    }
                }
                level==1 || current.month==0 -> {
                    SmallLabel("Month · optional")
                    ChoiceRows((1..12).toList(),3) { month ->
                        val part=DatePart(current.year,month)
                        DateTile(part.start.month.getDisplayName(TextStyle.SHORT,locale),month==current.month,
                            Modifier.weight(1f),hasFiles=days.keys.any { it!=null && it.year==part.year && it.monthValue==month }) {
                            choose(part)
                        }
                    }
                }
                else -> {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        SmallLabel("Day · optional")
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick={level=1}) { Text("Change month") }
                    }
                    val date=current.start.withDayOfMonth(1)
                    val week=WeekFields.of(locale).firstDayOfWeek
                    val offset=(date.dayOfWeek.value-week.value+7)%7
                    Row {
                        repeat(7) { i ->
                            Box(Modifier.weight(1f),contentAlignment=Alignment.Center) {
                                SmallLabel(week.plus(i.toLong()).getDisplayName(TextStyle.NARROW,locale))
                            }
                        }
                    }
                    ChoiceRows((1-offset..date.lengthOfMonth()).toList(),7) { d ->
                        if(d<1) Spacer(Modifier.weight(1f)) else {
                            val shot=date.withDayOfMonth(d)
                            DateTile(d.toString(),current.day==d,Modifier.weight(1f),days.containsKey(shot),
                                DatePart(date.year,date.monthValue,d).label(),
                                between=window.from!=null && window.to!=null && window.from!=window.to && window.includes(shot)
                            ) { choose(current.copy(day=d)) }
                        }
                    }
                }
            }
        }
    }
    val actions:@Composable ()->Unit={
        if(!window.valid) Text("Choose an end date on or after the start.",color=colors.error)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            TextButton(onClick={change("")}) {Text("Clear")}
            Spacer(Modifier.weight(1f))
            Button(enabled=window.valid && count>0,onClick={change(code)}) {
                Text(if(count==0)"No matches" else if(count==1)"Show 1 file" else "Show $count files")
            }
        }
    }
    val heading:@Composable ()->Unit={
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {Title("Filter by date")}
            GlyphButton(Mark.Close,"Cancel date filter",click=close)
        }
    }
    Dialog(close,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.padding(10.dp).widthIn(max=if(landscape)880.dp else 460.dp).fillMaxWidth(),
            shape=RoundedCornerShape(24.dp),color=colors.surface) {
            if(landscape) Row(Modifier.padding(16.dp,8.dp),horizontalArrangement=Arrangement.spacedBy(18.dp)) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                    heading(); fields(); actions()
                }
                Column(Modifier.weight(1.15f).verticalScroll(key(level,end) { rememberScrollState() })) { calendar() }
            } else Column(Modifier.padding(16.dp,8.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                heading()
                fields()
                Column(Modifier.weight(1f,fill=false).verticalScroll(key(level,end) { rememberScrollState() })) { calendar() }
                actions()
            }
        }
    }
}

@Composable private fun ChoiceRows(values:List<Int>,width:Int,content:@Composable RowScope.(Int)->Unit) {
    for(row in values.chunked(width)) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(2.dp)) {
        row.forEach { content(it) }
        if(row.size<width) repeat(width-row.size) { Spacer(Modifier.weight(1f)) }
    }
}

@Composable private fun DateTile(label:String,selected:Boolean,modifier:Modifier,hasFiles:Boolean=true,
                                 spoken:String?=null,between:Boolean=false,click:()->Unit) {
    val colors=MaterialTheme.colorScheme
    val fg=if(selected)colors.surface else colors.onSurface
    Box(modifier.heightIn(min=44.dp).clip(RoundedCornerShape(12.dp))
        .background(if(selected) colors.onSurface else if(between) Gold.copy(.38f) else if(hasFiles) colors.onSurface.copy(.08f) else colors.surface)
        .clickable(onClick=click).semantics {
            this.selected=selected
            if(spoken!=null) contentDescription=spoken
        },contentAlignment=Alignment.Center) {
        Text(label,fontWeight=if(hasFiles)FontWeight.Bold else FontWeight.Normal,
            color=if(hasFiles || selected || between) fg else fg.copy(.69f),fontSize=14.sp)
        if(hasFiles) Box(Modifier.align(Alignment.BottomCenter).padding(bottom=4.dp).size(4.dp)
            .background(if(selected) colors.surface else colors.secondary, RoundedCornerShape(2.dp)))
    }
}
