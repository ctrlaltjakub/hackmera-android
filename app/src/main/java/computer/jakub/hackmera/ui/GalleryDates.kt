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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.time.*
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.text.SimpleDateFormat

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

@Composable private fun DateInput(title:String,date:LocalDate,format:ShortDate,focus:DateField?,
                                  compact:Boolean,modifier:Modifier,select:(DateField)->Unit) {
    val colors=MaterialTheme.colorScheme
    val shape=RoundedCornerShape(14.dp)
    val fg=colors.onSurface
    Row(modifier.clip(shape).background(fg.copy(.07f)).padding(4.dp),
        verticalAlignment=Alignment.CenterVertically) {
        if(compact) Box(Modifier.widthIn(min=52.dp).padding(horizontal=4.dp)) { SmallLabel(title,fg) }
        Column(Modifier.weight(1f)) {
            if(!compact) Box(Modifier.padding(start=8.dp,top=3.dp)) { SmallLabel(title,fg) }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                format.order.forEachIndexed { index,part ->
                    if(index>0) Text(format.separators[index-1],fontSize=15.sp,color=fg)
                    val active=focus==part
                    val value=format.number(date,part)
                    val spoken=when(part) {
                        DateField.DAY -> date.dayOfMonth.toString()
                        DateField.MONTH -> date.month.getDisplayName(TextStyle.FULL,LocalConfiguration.current.locales[0])
                        DateField.YEAR -> date.year.toString()
                    }
                    Box(Modifier.weight(if(value.length>2) 1.3f else 1f).heightIn(min=48.dp)
                        .clip(RoundedCornerShape(10.dp)).background(if(active) Gold else colors.surface)
                        .clickable { select(part) }.semantics {
                            contentDescription="$title ${part.label}"
                            stateDescription=spoken
                            selected=active
                        },contentAlignment=Alignment.Center) {
                        Text(value,fontWeight=FontWeight.Bold,color=if(active) Ink else fg,fontSize=17.sp)
                    }
                }
            }
        }
    }
}

@Composable private fun DateDialog(days:Map<LocalDate?,Int>,selected:String,close:()->Unit,change:(String)->Unit) {
    val today=remember { LocalDate.now() }
    val locale=LocalConfiguration.current.locales[0]
    val context=LocalContext.current
    val format=remember(context,locale) {
        val pattern=(android.text.format.DateFormat.getDateFormat(context) as? SimpleDateFormat)?.toPattern()
        ShortDate(pattern,locale)
    }
    var end by rememberSaveable { mutableStateOf(false) }
    var level by rememberSaveable { mutableStateOf(DateField.DAY) }
    var code by rememberSaveable { mutableStateOf(DateWindow.read(selected).startingToday(today).encode()) }
    var unknown by rememberSaveable { mutableStateOf(selected=="undated") }
    val window=remember(code) { DateWindow.read(code) }
    val current=window.date(end,today)
    val count=remember(days,window,unknown) {
        if(unknown) days[null] ?: 0 else days.entries.sumOf { if(window.includes(it.key)) it.value else 0 }
    }
    val years=remember(days) { days.keys.mapNotNull { it?.year }.toSet() }
    fun choose(value:Int) {
        unknown=false
        code=window.changeField(end,level,value,today).encode()
    }
    val colors=MaterialTheme.colorScheme
    val landscape=LocalConfiguration.current.orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val fields:@Composable ()->Unit={
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val stacked=maxWidth<340.dp*LocalDensity.current.fontScale.coerceAtLeast(1f)
            @Composable fun Input(side:Boolean,modifier:Modifier) {
                DateInput(if(side) "To" else "From",window.date(side,today),format,
                    level.takeIf { end==side && !unknown },stacked,modifier) {
                    unknown=false
                    end=side
                    level=it
                }
            }
            if(stacked) Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Input(false,Modifier.fillMaxWidth())
                Input(true,Modifier.fillMaxWidth())
            } else Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Input(false,Modifier.weight(1f))
                Input(true,Modifier.weight(1f))
            }
        }
    }
    val calendar:@Composable ()->Unit={
        Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            if(days.containsKey(null)) {
                FilterChip(unknown,{unknown=!unknown},{Text("Date unknown")})
            }
            if(!unknown) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text(when(level) {
                        DateField.YEAR -> "Year"
                        DateField.MONTH -> "Month · ${current.year}"
                        DateField.DAY -> current.month.getDisplayName(TextStyle.FULL_STANDALONE,locale)+" "+current.year
                    },Modifier.weight(1f),fontWeight=FontWeight.Bold)
                    val month=level==DateField.DAY
                    TextButton(onClick={
                        code=window.choose(end,DatePart(current.year,if(month) current.monthValue else 0)).encode()
                    }) { Text(if(month) "Whole month" else "Whole year") }
                }
                when(level) {
                    DateField.YEAR -> {
                        val options=years+today.year+current.year
                        ChoiceRows(options.sortedDescending(),3) { year ->
                            DateTile(year.toString(),current.year==year,Modifier.weight(1f),
                                hasFiles=year in years,spoken="Year $year") { choose(year) }
                        }
                    }
                    DateField.MONTH -> {
                        ChoiceRows((1..12).toList(),3) { month ->
                            val name=Month.of(month)
                            DateTile(name.getDisplayName(TextStyle.SHORT,locale),month==current.monthValue,
                                Modifier.weight(1f),hasFiles=days.keys.any { it!=null && it.year==current.year && it.monthValue==month },
                                spoken=name.getDisplayName(TextStyle.FULL,locale)) { choose(month) }
                        }
                    }
                    DateField.DAY -> {
                        val date=current.withDayOfMonth(1)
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
                                DateTile(d.toString(),current.dayOfMonth==d,Modifier.weight(1f),days.containsKey(shot),
                                    DatePart(date.year,date.monthValue,d).label(locale),
                                    between=window.from!=window.to && window.includes(shot)
                                ) { choose(d) }
                            }
                        }
                    }
                }
            }
        }
    }
    val actions:@Composable ()->Unit={
        if(!unknown && !window.valid) Text("Choose an end date on or after the start.",color=colors.error)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            TextButton(onClick={change("")}) {Text("Clear")}
            Spacer(Modifier.weight(1f))
            Button(enabled=(unknown || window.valid) && count>0,onClick={change(if(unknown) "undated" else code)}) {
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
