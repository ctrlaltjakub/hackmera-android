package computer.jakub.hackmera.ui

import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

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
