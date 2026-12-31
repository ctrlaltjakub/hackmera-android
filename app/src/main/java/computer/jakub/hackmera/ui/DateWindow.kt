package computer.jakub.hackmera.ui

import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.DecimalStyle
import java.time.format.FormatStyle
import java.util.Locale

internal enum class DateField(val label:String) { DAY("day"), MONTH("month"), YEAR("year") }

/** Split the phone's short date into three independently tappable numbers.
 * The gallery stores Gregorian dates, including dates read directly from EXIF. */
internal class ShortDate(pattern:String?,locale:Locale) {
    val order:List<DateField>
    val separators:List<String>
    private val format:Map<DateField,DateTimeFormatter>
    init {
        val source=pattern.orEmpty().replace(Regex("'[^']*'"),"")
        val runs=Regex("d+|M+|L+|y+").findAll(source).toList()
        val fields=runs.map {
            when(it.value.first()) {
                'd' -> DateField.DAY
                'y' -> DateField.YEAR
                else -> DateField.MONTH
            }
        }
        val valid=fields.size==3 && fields.distinct().size==3
        order=if(valid) fields else DateField.entries
        separators=if(valid) runs.zipWithNext { a,b ->
            source.substring(a.range.last+1,b.range.first).trim().ifEmpty { "." }
        } else listOf(".",".")
        format=order.mapIndexed { i,field ->
            val length=if(valid) runs[i].value.length else 2
            val part=when(field) {
                DateField.DAY -> if(length==1) "d" else "dd"
                DateField.MONTH -> if(length==1) "M" else "MM"
                DateField.YEAR -> if(length==2) "uu" else "uuuu"
            }
            field to DateTimeFormatter.ofPattern(part,locale).withDecimalStyle(DecimalStyle.of(locale))
        }.toMap()
    }
    fun number(date:LocalDate,field:DateField):String=date.format(format.getValue(field))
}

/** A partially specified date is an inclusive period. Keep the chosen precision
 * when editing either endpoint, including February in leap years. */
internal data class DatePart(val year:Int,val month:Int=0,val day:Int=0) {
    init { require(month!=0 || day==0) }
    val start:LocalDate=LocalDate.of(year,month.coerceAtLeast(1),day.coerceAtLeast(1))
    val end:LocalDate=when {
        month==0 -> LocalDate.of(year,12,31)
        day==0 -> YearMonth.from(start).atEndOfMonth()
        else -> start
    }
    fun label(locale:Locale=Locale.getDefault()):String = when {
        month==0 -> year.toString()
        day==0 -> start.format(DateTimeFormatter.ofPattern("MMM uuuu",locale))
        else -> start.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
    }
    fun encode()="$year.$month.$day"
    companion object {
        fun read(code:String):DatePart {
            val (y,m,d)=code.split('.').map(String::toInt)
            return DatePart(y,m,d)
        }
    }
}

internal data class DateWindow(val from:DatePart?=null,val to:DatePart?=null,
    val unknown:Boolean=false,val edited:Int=0) {
    val valid get()=unknown || from==null || to==null || !from.start.isAfter(to.end)
    fun choose(end:Boolean,part:DatePart):DateWindow {
        val touched=edited or if(end) 2 else 1
        return DateWindow(if(!end || edited and 1==0) part else from,
            if(end || edited and 2==0) part else to,edited=touched)
    }
    fun date(end:Boolean,today:LocalDate):LocalDate=(if(end) to?.end else from?.start) ?: today
    // Leaving edited at zero means either endpoint can still be chosen first.
    fun startingToday(today:LocalDate):DateWindow {
        if(from!=null && to!=null) return this
        val part=DatePart(today.year,today.monthValue,today.dayOfMonth)
        return DateWindow(part,part)
    }
    fun changeField(end:Boolean,field:DateField,value:Int,today:LocalDate):DateWindow {
        val current=date(end,today)
        // LocalDate clamps the day for short months and non-leap years.
        val next=when(field) {
            DateField.DAY -> current.withDayOfMonth(value)
            DateField.MONTH -> current.withMonth(value)
            DateField.YEAR -> current.withYear(value)
        }
        return choose(end,DatePart(next.year,next.monthValue,next.dayOfMonth))
    }
    fun includes(value:LocalDate?):Boolean {
        if(unknown) return value==null
        if(from==null || to==null) return true
        return value!=null && !value.isBefore(from.start) && !value.isAfter(to.end)
    }
    fun label()=when {
        unknown -> "Date unknown"
        from==null || to==null -> "All dates"
        from==to -> from.label()
        else -> from.label()+" – "+to.label()
    }
    fun encode()=when {
        unknown -> "undated"
        from==null || to==null -> ""
        else -> "${from.encode()}/${to.encode()}/$edited"
    }
    companion object {
        fun read(code:String):DateWindow=when(code) {
            "" -> DateWindow()
            "undated" -> DateWindow(unknown=true)
            else -> runCatching {
                val (first,last,edited)=code.split('/')
                DateWindow(DatePart.read(first),DatePart.read(last),edited=edited.toInt())
            }.getOrDefault(DateWindow())
        }
    }
}
