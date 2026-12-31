package com.rotalex.videostudio.core.engine.i18n

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Deterministic number, currency, date and duration formatting for the
 * locales in [LocaleProfiles]. No `java.text` / `java.time` locale data:
 * the same input must render byte-identically on every machine, which is
 * the whole point of a render factory. Patterns use the familiar
 * `yyyy MM dd HH mm ss` letters, restricted to what captions and overlays
 * need.
 */

/** A civil date-time value; the caller owns time zones. */
data class CivilDateTime(
    val year: Int,
    val month: Int,
    val day: Int,
    val hour: Int = 0,
    val minute: Int = 0,
    val second: Int = 0,
) {
    init {
        require(month in 1..12) { "month out of range: $month" }
        require(day in 1..daysInMonth(year, month)) { "day out of range: $year-$month-$day" }
        require(hour in 0..23) { "hour out of range: $hour" }
        require(minute in 0..59) { "minute out of range: $minute" }
        require(second in 0..60) { "second out of range: $second" }
    }

    /** Day of week, 1 = Monday .. 7 = Sunday (proleptic Gregorian). */
    val dayOfWeek: Int get() = dayOfWeekOf(year, month, day)

    /** Day of year, 1-based. */
    val dayOfYear: Int
        get() = (1 until month).sumOf { daysInMonth(year, it) } + day

    /** True for leap years. */
    val isLeapYear: Boolean get() = isLeap(year)

    companion object {
        fun isLeap(year: Int): Boolean = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)

        fun daysInMonth(
            year: Int,
            month: Int,
        ): Int =
            when (month) {
                1, 3, 5, 7, 8, 10, 12 -> 31
                4, 6, 9, 11 -> 30
                2 -> if (isLeap(year)) 29 else 28
                else -> throw IllegalArgumentException("month out of range: $month")
            }

        /** Sakamoto's algorithm; 1 = Monday .. 7 = Sunday. */
        fun dayOfWeekOf(
            year: Int,
            month: Int,
            day: Int,
        ): Int {
            val offsets = intArrayOf(0, 3, 2, 5, 0, 3, 5, 1, 4, 6, 2, 4)
            var y = year
            if (month < 3) y -= 1
            val sundayZero = (y + y / 4 - y / 100 + y / 400 + offsets[month - 1] + day) % 7
            return if (sundayZero == 0) 7 else sundayZero
        }

        /** Days since 1970-01-01 (Howard Hinnant's civil algorithm). */
        fun daysSinceEpoch(
            year: Int,
            month: Int,
            day: Int,
        ): Long {
            var y = year.toLong()
            if (month <= 2) y -= 1
            val era = if (y >= 0) y else y - 399
            val eraDiv = era / 400
            val yoe = y - eraDiv * 400
            val mp = ((month + 9) % 12).toLong()
            val doy = (153 * mp + 2) / 5 + day - 1
            val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
            return eraDiv * 146097 + doe - 719468
        }

        /** Inverse of [daysSinceEpoch], at midnight. */
        fun fromDaysSinceEpoch(days: Long): CivilDateTime {
            val z = days + 719468
            val era = if (z >= 0) z else z - 146096
            val eraDiv = era / 146097
            val doe = z - eraDiv * 146097
            val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
            var y = yoe + eraDiv * 400
            val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
            val mp = (5 * doy + 2) / 153
            val d = (doy - (153 * mp + 2) / 5 + 1).toInt()
            val m = if (mp < 10) (mp + 3).toInt() else (mp - 9).toInt()
            if (m <= 2) y += 1
            return CivilDateTime(y.toInt(), m, d)
        }

        /** Parses `yyyy-MM-dd` optionally followed by `THH:mm[:ss]`. */
        fun parseIso(raw: String): CivilDateTime {
            val parts = raw.trim().split('T', ' ')
            val dateParts = parts[0].split('-')
            require(dateParts.size == 3) { "invalid ISO date: '$raw'" }
            val timeParts = if (parts.size > 1) parts[1].split(':') else emptyList()
            return CivilDateTime(
                year = dateParts[0].toInt(),
                month = dateParts[1].toInt(),
                day = dateParts[2].toInt(),
                hour = timeParts.getOrNull(0)?.toInt() ?: 0,
                minute = timeParts.getOrNull(1)?.toInt() ?: 0,
                second = timeParts.getOrNull(2)?.substringBefore('.')?.toInt() ?: 0,
            )
        }
    }

    /** ISO rendering `yyyy-MM-ddTHH:mm:ss`. */
    fun toIso(): String = "%04d-%02d-%02dT%02d:%02d:%02d".format(year, month, day, hour, minute, second)

    /** This date plus [days] (may be negative), keeping the time. */
    fun plusDays(days: Long): CivilDateTime {
        val base = fromDaysSinceEpoch(daysSinceEpoch(year, month, day) + days)
        return base.copy(hour = hour, minute = minute, second = second)
    }

    /** Whole days from this date to [other] (negative when earlier). */
    fun daysUntil(other: CivilDateTime): Long =
        daysSinceEpoch(other.year, other.month, other.day) -
            daysSinceEpoch(year, month, day)
}

/** Month and weekday names for one language (Monday-first weekdays). */
data class MonthDayNames(
    val months: List<String>,
    val monthsShort: List<String>,
    val weekdays: List<String>,
    val weekdaysShort: List<String>,
) {
    init {
        require(months.size == 12 && monthsShort.size == 12) { "need 12 month names" }
        require(weekdays.size == 7 && weekdaysShort.size == 7) { "need 7 weekday names" }
    }
}

/** Number / date / duration formatting entry points. */
object NumberFormats {
    private val NAMES: Map<String, MonthDayNames> =
        mapOf(
            "en" to
                MonthDayNames(
                    months =
                        listOf(
                            "January",
                            "February",
                            "March",
                            "April",
                            "May",
                            "June",
                            "July",
                            "August",
                            "September",
                            "October",
                            "November",
                            "December",
                        ),
                    monthsShort = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"),
                    weekdays = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"),
                    weekdaysShort = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"),
                ),
            "es" to
                MonthDayNames(
                    months =
                        listOf(
                            "enero",
                            "febrero",
                            "marzo",
                            "abril",
                            "mayo",
                            "junio",
                            "julio",
                            "agosto",
                            "septiembre",
                            "octubre",
                            "noviembre",
                            "diciembre",
                        ),
                    monthsShort = listOf("ene", "feb", "mar", "abr", "may", "jun", "jul", "ago", "sep", "oct", "nov", "dic"),
                    weekdays = listOf("lunes", "martes", "miércoles", "jueves", "viernes", "sábado", "domingo"),
                    weekdaysShort = listOf("lun", "mar", "mié", "jue", "vie", "sáb", "dom"),
                ),
            "pt" to
                MonthDayNames(
                    months =
                        listOf(
                            "janeiro",
                            "fevereiro",
                            "março",
                            "abril",
                            "maio",
                            "junho",
                            "julho",
                            "agosto",
                            "setembro",
                            "outubro",
                            "novembro",
                            "dezembro",
                        ),
                    monthsShort = listOf("jan", "fev", "mar", "abr", "mai", "jun", "jul", "ago", "set", "out", "nov", "dez"),
                    weekdays = listOf("segunda-feira", "terça-feira", "quarta-feira", "quinta-feira", "sexta-feira", "sábado", "domingo"),
                    weekdaysShort = listOf("seg", "ter", "qua", "qui", "sex", "sáb", "dom"),
                ),
            "fr" to
                MonthDayNames(
                    months =
                        listOf(
                            "janvier",
                            "février",
                            "mars",
                            "avril",
                            "mai",
                            "juin",
                            "juillet",
                            "août",
                            "septembre",
                            "octobre",
                            "novembre",
                            "décembre",
                        ),
                    monthsShort =
                        listOf(
                            "janv.",
                            "févr.",
                            "mars",
                            "avr.",
                            "mai",
                            "juin",
                            "juil.",
                            "août",
                            "sept.",
                            "oct.",
                            "nov.",
                            "déc.",
                        ),
                    weekdays = listOf("lundi", "mardi", "mercredi", "jeudi", "vendredi", "samedi", "dimanche"),
                    weekdaysShort = listOf("lun.", "mar.", "mer.", "jeu.", "ven.", "sam.", "dim."),
                ),
            "de" to
                MonthDayNames(
                    months =
                        listOf(
                            "Januar",
                            "Februar",
                            "März",
                            "April",
                            "Mai",
                            "Juni",
                            "Juli",
                            "August",
                            "September",
                            "Oktober",
                            "November",
                            "Dezember",
                        ),
                    monthsShort = listOf("Jan", "Feb", "Mär", "Apr", "Mai", "Jun", "Jul", "Aug", "Sep", "Okt", "Nov", "Dez"),
                    weekdays = listOf("Montag", "Dienstag", "Mittwoch", "Donnerstag", "Freitag", "Samstag", "Sonntag"),
                    weekdaysShort = listOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So"),
                ),
            "it" to
                MonthDayNames(
                    months =
                        listOf(
                            "gennaio",
                            "febbraio",
                            "marzo",
                            "aprile",
                            "maggio",
                            "giugno",
                            "luglio",
                            "agosto",
                            "settembre",
                            "ottobre",
                            "novembre",
                            "dicembre",
                        ),
                    monthsShort = listOf("gen", "feb", "mar", "apr", "mag", "giu", "lug", "ago", "set", "ott", "nov", "dic"),
                    weekdays = listOf("lunedì", "martedì", "mercoledì", "giovedì", "venerdì", "sabato", "domenica"),
                    weekdaysShort = listOf("lun", "mar", "mer", "gio", "ven", "sab", "dom"),
                ),
            "nl" to
                MonthDayNames(
                    months =
                        listOf(
                            "januari",
                            "februari",
                            "maart",
                            "april",
                            "mei",
                            "juni",
                            "juli",
                            "augustus",
                            "september",
                            "oktober",
                            "november",
                            "december",
                        ),
                    monthsShort = listOf("jan", "feb", "mrt", "apr", "mei", "jun", "jul", "aug", "sep", "okt", "nov", "dec"),
                    weekdays = listOf("maandag", "dinsdag", "woensdag", "donderdag", "vrijdag", "zaterdag", "zondag"),
                    weekdaysShort = listOf("ma", "di", "wo", "do", "vr", "za", "zo"),
                ),
            "ru" to
                MonthDayNames(
                    months =
                        listOf(
                            "января",
                            "февраля",
                            "марта",
                            "апреля",
                            "мая",
                            "июня",
                            "июля",
                            "августа",
                            "сентября",
                            "октября",
                            "ноября",
                            "декабря",
                        ),
                    monthsShort =
                        listOf(
                            "янв.",
                            "февр.",
                            "мар.",
                            "апр.",
                            "мая",
                            "июн.",
                            "июл.",
                            "авг.",
                            "сент.",
                            "окт.",
                            "нояб.",
                            "дек.",
                        ),
                    weekdays = listOf("понедельник", "вторник", "среда", "четверг", "пятница", "суббота", "воскресенье"),
                    weekdaysShort = listOf("пн", "вт", "ср", "чт", "пт", "сб", "вс"),
                ),
            "uk" to
                MonthDayNames(
                    months =
                        listOf(
                            "січня",
                            "лютого",
                            "березня",
                            "квітня",
                            "травня",
                            "червня",
                            "липня",
                            "серпня",
                            "вересня",
                            "жовтня",
                            "листопада",
                            "грудня",
                        ),
                    monthsShort =
                        listOf(
                            "січ.",
                            "лют.",
                            "бер.",
                            "квіт.",
                            "трав.",
                            "черв.",
                            "лип.",
                            "серп.",
                            "вер.",
                            "жовт.",
                            "лист.",
                            "груд.",
                        ),
                    weekdays = listOf("понеділок", "вівторок", "середа", "четвер", "пʼятниця", "субота", "неділя"),
                    weekdaysShort = listOf("пн", "вт", "ср", "чт", "пт", "сб", "нд"),
                ),
            "pl" to
                MonthDayNames(
                    months =
                        listOf(
                            "stycznia",
                            "lutego",
                            "marca",
                            "kwietnia",
                            "maja",
                            "czerwca",
                            "lipca",
                            "sierpnia",
                            "września",
                            "października",
                            "listopada",
                            "grudnia",
                        ),
                    monthsShort = listOf("sty", "lut", "mar", "kwi", "maj", "cze", "lip", "sie", "wrz", "paź", "lis", "gru"),
                    weekdays = listOf("poniedziałek", "wtorek", "środa", "czwartek", "piątek", "sobota", "niedziela"),
                    weekdaysShort = listOf("pon.", "wt.", "śr.", "czw.", "pt.", "sob.", "niedz."),
                ),
            "tr" to
                MonthDayNames(
                    months =
                        listOf(
                            "Ocak",
                            "Şubat",
                            "Mart",
                            "Nisan",
                            "Mayıs",
                            "Haziran",
                            "Temmuz",
                            "Ağustos",
                            "Eylül",
                            "Ekim",
                            "Kasım",
                            "Aralık",
                        ),
                    monthsShort = listOf("Oca", "Şub", "Mar", "Nis", "May", "Haz", "Tem", "Ağu", "Eyl", "Eki", "Kas", "Ara"),
                    weekdays = listOf("Pazartesi", "Salı", "Çarşamba", "Perşembe", "Cuma", "Cumartesi", "Pazar"),
                    weekdaysShort = listOf("Pzt", "Sal", "Çar", "Per", "Cum", "Cmt", "Paz"),
                ),
            "ca" to
                MonthDayNames(
                    months =
                        listOf(
                            "gener",
                            "febrer",
                            "març",
                            "abril",
                            "maig",
                            "juny",
                            "juliol",
                            "agost",
                            "setembre",
                            "octubre",
                            "novembre",
                            "desembre",
                        ),
                    monthsShort = listOf("gen", "febr", "març", "abr", "maig", "juny", "jul", "ag", "set", "oct", "nov", "des"),
                    weekdays = listOf("dilluns", "dimarts", "dimecres", "dijous", "divendres", "dissabte", "diumenge"),
                    weekdaysShort = listOf("dl", "dt", "dc", "dj", "dv", "ds", "dg"),
                ),
            "ja" to
                MonthDayNames(
                    months = listOf("1月", "2月", "3月", "4月", "5月", "6月", "7月", "8月", "9月", "10月", "11月", "12月"),
                    monthsShort = listOf("1月", "2月", "3月", "4月", "5月", "6月", "7月", "8月", "9月", "10月", "11月", "12月"),
                    weekdays = listOf("月曜日", "火曜日", "水曜日", "木曜日", "金曜日", "土曜日", "日曜日"),
                    weekdaysShort = listOf("月", "火", "水", "木", "金", "土", "日"),
                ),
            "ko" to
                MonthDayNames(
                    months = listOf("1월", "2월", "3월", "4월", "5월", "6월", "7월", "8월", "9월", "10월", "11월", "12월"),
                    monthsShort = listOf("1월", "2월", "3월", "4월", "5월", "6월", "7월", "8월", "9월", "10월", "11월", "12월"),
                    weekdays = listOf("월요일", "화요일", "수요일", "목요일", "금요일", "토요일", "일요일"),
                    weekdaysShort = listOf("월", "화", "수", "목", "금", "토", "일"),
                ),
            "zh" to
                MonthDayNames(
                    months = listOf("一月", "二月", "三月", "四月", "五月", "六月", "七月", "八月", "九月", "十月", "十一月", "十二月"),
                    monthsShort = listOf("1月", "2月", "3月", "4月", "5月", "6月", "7月", "8月", "9月", "10月", "11月", "12月"),
                    weekdays = listOf("星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日"),
                    weekdaysShort = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日"),
                ),
            "ar" to
                MonthDayNames(
                    months =
                        listOf(
                            "يناير",
                            "فبراير",
                            "مارس",
                            "أبريل",
                            "مايو",
                            "يونيو",
                            "يوليو",
                            "أغسطس",
                            "سبتمبر",
                            "أكتوبر",
                            "نوفمبر",
                            "ديسمبر",
                        ),
                    monthsShort =
                        listOf(
                            "يناير",
                            "فبراير",
                            "مارس",
                            "أبريل",
                            "مايو",
                            "يونيو",
                            "يوليو",
                            "أغسطس",
                            "سبتمبر",
                            "أكتوبر",
                            "نوفمبر",
                            "ديسمبر",
                        ),
                    weekdays = listOf("الاثنين", "الثلاثاء", "الأربعاء", "الخميس", "الجمعة", "السبت", "الأحد"),
                    weekdaysShort = listOf("الاثنين", "الثلاثاء", "الأربعاء", "الخميس", "الجمعة", "السبت", "الأحد"),
                ),
        )

    /** Month/weekday names for [language], English when unknown. */
    fun namesFor(language: String): MonthDayNames = NAMES[language.lowercase()] ?: NAMES.getValue("en")

    /** Languages with built-in month/weekday names, sorted. */
    fun namedLanguages(): List<String> = NAMES.keys.sorted()

    // ---- Decimal numbers ------------------------------------------------

    /**
     * Formats [value] with the profile's separators and grouping.
     * Rounding is half-up at [maxFractionDigits]; trailing zeros are
     * trimmed down to [minFractionDigits].
     */
    fun formatDecimal(
        value: Double,
        profile: LocaleProfile,
        minFractionDigits: Int = 0,
        maxFractionDigits: Int = 3,
        useGrouping: Boolean = true,
    ): String {
        require(value.isFinite()) { "cannot format non-finite number: $value" }
        require(minFractionDigits in 0..10) { "minFractionDigits out of range" }
        require(maxFractionDigits in minFractionDigits..10) { "maxFractionDigits out of range" }
        val negative = value < 0
        val scale = 10.0.pow(maxFractionDigits)
        val rounded = floor(abs(value) * scale + 0.5) / scale
        val intPart = floor(rounded).toLong()
        var fraction = ((rounded - intPart) * scale).roundToLong()
        var integer = intPart
        if (fraction >= scale.toLong() && maxFractionDigits > 0) {
            integer += 1
            fraction = 0
        }
        var fractionText =
            if (maxFractionDigits == 0) {
                ""
            } else {
                fraction.toString().padStart(maxFractionDigits, '0')
            }
        while (fractionText.length > minFractionDigits && fractionText.endsWith('0')) {
            fractionText = fractionText.dropLast(1)
        }
        val intText = groupInteger(integer.toString(), profile, useGrouping)
        val sign = if (negative && (integer != 0L || fraction != 0L)) "-" else ""
        return if (fractionText.isEmpty()) {
            "$sign$intText"
        } else {
            "$sign$intText${profile.decimalSeparator}$fractionText"
        }
    }

    /** Integer formatting with grouping. */
    fun formatInteger(
        value: Long,
        profile: LocaleProfile,
        useGrouping: Boolean = true,
    ): String {
        val sign = if (value < 0) "-" else ""
        return sign + groupInteger(abs(value).toString(), profile, useGrouping)
    }

    private fun groupInteger(
        digits: String,
        profile: LocaleProfile,
        useGrouping: Boolean,
    ): String {
        if (!useGrouping || profile.grouping == DigitGrouping.NONE || digits.length <= 3) {
            return digits
        }
        val separator = profile.groupSeparator
        return when (profile.grouping) {
            DigitGrouping.WESTERN -> {
                val groups = mutableListOf<String>()
                var end = digits.length
                while (end > 0) {
                    val start = maxOf(0, end - 3)
                    groups += digits.substring(start, end)
                    end = start
                }
                groups.reversed().joinToString(separator)
            }
            DigitGrouping.INDIAN -> {
                // 12,34,567: last group of 3, then groups of 2.
                val tail = digits.takeLast(3)
                var head = digits.dropLast(3)
                val groups = mutableListOf<String>()
                while (head.length > 2) {
                    groups += head.takeLast(2)
                    head = head.dropLast(2)
                }
                if (head.isNotEmpty()) groups += head
                (groups.reversed() + tail).joinToString(separator)
            }
            DigitGrouping.NONE -> digits
        }
    }

    /**
     * Parses a number written in [profile] conventions. Both the profile
     * separators and plain `.` decimals are accepted when unambiguous;
     * returns null on garbage instead of throwing (user input).
     */
    fun parseDecimal(
        raw: String,
        profile: LocaleProfile,
    ): Double? {
        var text = raw.trim().replace(" ", "").replace(" ", "")
        if (text.isEmpty()) return null
        var sign = 1.0
        if (text.startsWith("-")) {
            sign = -1.0
            text = text.drop(1)
        } else if (text.startsWith("+")) {
            text = text.drop(1)
        }
        val decimal = profile.decimalSeparator
        val group = profile.groupSeparator
        if (decimal != "." && text.contains(decimal)) {
            if (group.isNotEmpty() && group != decimal) text = text.replace(group, "")
            text = text.replace(decimal, ".")
        } else if (decimal == "." && text.contains(".")) {
            // Decimal point present: group separators are just grouping.
            if (group.isNotEmpty() && group != ".") text = text.replace(group, "")
        } else if (group.isNotEmpty() && text.contains(group)) {
            // Only grouping separators present: 1.234 in es means 1234,
            // but 1.5 typed by a user means 1.5. Three digits after the
            // last separator reads as grouping; anything else as decimal.
            val lastGroup = text.lastIndexOf(group)
            val after = text.length - lastGroup - group.length
            text =
                if (after == 3 &&
                    text.count { it.toString() == group } >= 1 &&
                    text.substring(lastGroup + group.length).all { it.isDigit() }
                ) {
                    text.replace(group, "")
                } else {
                    text.replace(group, ".")
                }
        }
        if (text.count { it == '.' } > 1) return null
        if (text.any { !it.isDigit() && it != '.' }) return null
        return text.toDoubleOrNull()?.times(sign)
    }

    /** Percent: `0.125` -> `12,5 %` (es) / `12.5%` (en). */
    fun formatPercent(
        fraction: Double,
        profile: LocaleProfile,
        maxFractionDigits: Int = 1,
    ): String {
        val number = formatDecimal(fraction * 100, profile, 0, maxFractionDigits)
        return when (profile.tag.language) {
            "en", "ja", "zh", "ko", "th" -> "$number%"
            "tr" -> "%$number"
            else -> "$number %"
        }
    }

    // ---- Currency ---------------------------------------------------------

    /** ISO 4217 symbol and minor-unit digits for shipped currencies. */
    data class CurrencyInfo(
        val code: String,
        val symbol: String,
        val fractionDigits: Int,
    )

    private val CURRENCIES: Map<String, CurrencyInfo> =
        listOf(
            CurrencyInfo("USD", "$", 2),
            CurrencyInfo("EUR", "€", 2),
            CurrencyInfo("GBP", "£", 2),
            CurrencyInfo("JPY", "¥", 0),
            CurrencyInfo("CNY", "¥", 2),
            CurrencyInfo("KRW", "₩", 0),
            CurrencyInfo("ARS", "$", 2),
            CurrencyInfo("MXN", "$", 2),
            CurrencyInfo("BRL", "R$", 2),
            CurrencyInfo("CLP", "$", 0),
            CurrencyInfo("COP", "$", 0),
            CurrencyInfo("PEN", "S/", 2),
            CurrencyInfo("UYU", "\$U", 2),
            CurrencyInfo("PYG", "₲", 0),
            CurrencyInfo("BOB", "Bs", 2),
            CurrencyInfo("VES", "Bs", 2),
            CurrencyInfo("INR", "₹", 2),
            CurrencyInfo("RUB", "₽", 2),
            CurrencyInfo("UAH", "₴", 2),
            CurrencyInfo("PLN", "zł", 2),
            CurrencyInfo("CZK", "Kč", 2),
            CurrencyInfo("HUF", "Ft", 0),
            CurrencyInfo("RON", "lei", 2),
            CurrencyInfo("BGN", "лв", 2),
            CurrencyInfo("RSD", "дин", 2),
            CurrencyInfo("TRY", "₺", 2),
            CurrencyInfo("SEK", "kr", 2),
            CurrencyInfo("DKK", "kr", 2),
            CurrencyInfo("NOK", "kr", 2),
            CurrencyInfo("CHF", "CHF", 2),
            CurrencyInfo("CAD", "$", 2),
            CurrencyInfo("AUD", "$", 2),
            CurrencyInfo("NZD", "$", 2),
            CurrencyInfo("ZAR", "R", 2),
            CurrencyInfo("EGP", "E£", 2),
            CurrencyInfo("SAR", "ر.س", 2),
            CurrencyInfo("AED", "د.إ", 2),
            CurrencyInfo("ILS", "₪", 2),
            CurrencyInfo("IRR", "﷼", 0),
            CurrencyInfo("PKR", "Rs", 2),
            CurrencyInfo("BDT", "৳", 2),
            CurrencyInfo("THB", "฿", 2),
            CurrencyInfo("VND", "₫", 0),
            CurrencyInfo("IDR", "Rp", 0),
            CurrencyInfo("MYR", "RM", 2),
            CurrencyInfo("PHP", "₱", 2),
            CurrencyInfo("SGD", "$", 2),
            CurrencyInfo("HKD", "$", 2),
            CurrencyInfo("TWD", "NT$", 0),
            CurrencyInfo("NGN", "₦", 2),
            CurrencyInfo("KES", "KSh", 2),
        ).associateBy { it.code }

    /** Currency metadata, defaulting to code-as-symbol with 2 digits. */
    fun currencyInfo(code: String): CurrencyInfo = CURRENCIES[code.uppercase()] ?: CurrencyInfo(code.uppercase(), code.uppercase(), 2)

    /** All built-in currency codes, sorted. */
    fun currencyCodes(): List<String> = CURRENCIES.keys.sorted()

    /**
     * Formats an amount in [currencyCode] for [profile]: symbol placement
     * follows the profile, fraction digits follow the currency.
     */
    fun formatCurrency(
        amount: Double,
        currencyCode: String,
        profile: LocaleProfile,
    ): String {
        val info = currencyInfo(currencyCode)
        val number =
            formatDecimal(
                abs(amount),
                profile,
                minFractionDigits = info.fractionDigits,
                maxFractionDigits = info.fractionDigits,
            )
        val sign = if (amount < 0) "-" else ""
        return if (profile.currencyPrefix) {
            "$sign${info.symbol}$number"
        } else {
            "$sign$number ${info.symbol}"
        }
    }

    // ---- Compact / ordinal ------------------------------------------------

    private data class CompactScale(
        val threshold: Double,
        val suffixes: Map<String, String>,
    )

    private val COMPACT_SCALES: List<CompactScale> =
        listOf(
            CompactScale(
                1e12,
                mapOf("en" to "T", "es" to " B", "pt" to " tri", "fr" to " Bn", "de" to " Bio."),
            ),
            CompactScale(
                1e9,
                mapOf("en" to "B", "es" to " mil M", "pt" to " bi", "fr" to " Md", "de" to " Mrd."),
            ),
            CompactScale(
                1e6,
                mapOf("en" to "M", "es" to " M", "pt" to " mi", "fr" to " M", "de" to " Mio."),
            ),
            CompactScale(
                1e3,
                mapOf("en" to "K", "es" to " mil", "pt" to " mil", "fr" to " k", "de" to " Tsd."),
            ),
        )

    /**
     * Compact counter formatting for view counts: `1234567` -> `1,2 M`
     * (es) / `1.2M` (en). Below 1000 the plain grouped number is used.
     */
    fun formatCompact(
        value: Double,
        profile: LocaleProfile,
    ): String {
        val language = profile.tag.language
        val magnitude = abs(value)
        for (scale in COMPACT_SCALES) {
            if (magnitude >= scale.threshold) {
                val scaled = value / scale.threshold
                val suffix = scale.suffixes[language] ?: scale.suffixes.getValue("en")
                val digits = if (abs(scaled) >= 100) 0 else 1
                return formatDecimal(scaled, profile, 0, digits) + suffix
            }
        }
        return formatDecimal(value, profile, 0, 0)
    }

    /**
     * Ordinal rendering: `1st/2nd/3rd/4th` (en), `1.º` (es), `1er/2e`
     * (fr), `1.` (de and most others), `第1` (zh/ja).
     */
    fun formatOrdinal(
        value: Long,
        profile: LocaleProfile,
    ): String =
        when (profile.tag.language) {
            "en" -> {
                val suffix =
                    when (PluralRules.ordinalCategory("en", value)) {
                        PluralCategory.ONE -> "st"
                        PluralCategory.TWO -> "nd"
                        PluralCategory.FEW -> "rd"
                        else -> "th"
                    }
                "$value$suffix"
            }
            "es", "pt", "it" -> "$value.º"
            "fr" -> if (value == 1L) "1er" else "$value" + "e"
            "zh", "ja" -> "第$value"
            "ko" -> "제$value"
            "ar" -> "$value"
            "he" -> "$value"
            else -> "$value."
        }

    // ---- Dates ------------------------------------------------------------

    /**
     * Formats [dateTime] with a pattern of `yyyy yy MMMM MMM MM M dd d
     * EEEE EEE HH H hh h mm ss a` tokens; `'quoted'` text is literal.
     * Unknown letters pass through unchanged.
     */
    fun formatDate(
        dateTime: CivilDateTime,
        pattern: String,
        profile: LocaleProfile,
    ): String {
        val names = namesFor(profile.tag.language)
        val out = StringBuilder()
        var i = 0
        while (i < pattern.length) {
            val ch = pattern[i]
            if (ch == '\'') {
                val end = pattern.indexOf('\'', i + 1)
                if (end < 0) {
                    out.append(pattern.substring(i + 1))
                    break
                }
                out.append(pattern.substring(i + 1, end))
                i = end + 1
                continue
            }
            if (!ch.isLetter()) {
                out.append(ch)
                i++
                continue
            }
            var j = i
            while (j < pattern.length && pattern[j] == ch) j++
            val count = j - i
            val hour12 =
                when {
                    dateTime.hour % 12 == 0 -> 12
                    else -> dateTime.hour % 12
                }
            out.append(
                when (ch) {
                    'y' ->
                        if (count <= 2) {
                            (dateTime.year % 100).toString().padStart(2, '0')
                        } else {
                            dateTime.year.toString().padStart(4, '0')
                        }
                    'M' ->
                        when {
                            count >= 4 -> names.months[dateTime.month - 1]
                            count == 3 -> names.monthsShort[dateTime.month - 1]
                            count == 2 -> dateTime.month.toString().padStart(2, '0')
                            else -> dateTime.month.toString()
                        }
                    'd' ->
                        if (count >= 2) {
                            dateTime.day.toString().padStart(2, '0')
                        } else {
                            dateTime.day.toString()
                        }
                    'E' ->
                        if (count >= 4) {
                            names.weekdays[dateTime.dayOfWeek - 1]
                        } else {
                            names.weekdaysShort[dateTime.dayOfWeek - 1]
                        }
                    'H' ->
                        if (count >= 2) {
                            dateTime.hour.toString().padStart(2, '0')
                        } else {
                            dateTime.hour.toString()
                        }
                    'h' ->
                        if (count >= 2) {
                            hour12.toString().padStart(2, '0')
                        } else {
                            hour12.toString()
                        }
                    'm' -> dateTime.minute.toString().padStart(2, '0')
                    's' -> dateTime.second.toString().padStart(2, '0')
                    'a' -> amPmMarker(dateTime.hour, profile.tag.language)
                    else -> pattern.substring(i, j)
                },
            )
            i = j
        }
        return out.toString()
    }

    /** AM/PM marker in the language's convention. */
    fun amPmMarker(
        hour: Int,
        language: String,
    ): String {
        val am = hour < 12
        return when (language) {
            "es" -> if (am) "a. m." else "p. m."
            "pt" -> if (am) "AM" else "PM"
            "ja" -> if (am) "午前" else "午後"
            "ko" -> if (am) "오전" else "오후"
            "zh" -> if (am) "上午" else "下午"
            "ar" -> if (am) "ص" else "م"
            else -> if (am) "AM" else "PM"
        }
    }

    /** Profile date pattern applied to [dateTime]. */
    fun formatDate(
        dateTime: CivilDateTime,
        profile: LocaleProfile,
    ): String = formatDate(dateTime, profile.datePattern, profile)

    /** Profile time pattern applied to [dateTime]. */
    fun formatTime(
        dateTime: CivilDateTime,
        profile: LocaleProfile,
    ): String = formatDate(dateTime, profile.timePattern, profile)

    /** Long form: `30 de diciembre de 2026` (es), `December 30, 2026` (en). */
    fun formatDateLong(
        dateTime: CivilDateTime,
        profile: LocaleProfile,
    ): String {
        val names = namesFor(profile.tag.language)
        val month = names.months[dateTime.month - 1]
        return when (profile.tag.language) {
            "en" -> "$month ${dateTime.day}, ${dateTime.year}"
            "es", "gl", "ca" -> "${dateTime.day} de $month de ${dateTime.year}"
            "pt" -> "${dateTime.day} de $month de ${dateTime.year}"
            "fr" -> "${dateTime.day} $month ${dateTime.year}"
            "de" -> "${dateTime.day}. $month ${dateTime.year}"
            "it" -> "${dateTime.day} $month ${dateTime.year}"
            "ja", "zh" -> "${dateTime.year}年${dateTime.month}月${dateTime.day}日"
            "ko" -> "${dateTime.year}년 ${dateTime.month}월 ${dateTime.day}일"
            else -> formatDate(dateTime, profile)
        }
    }

    // ---- Relative time ------------------------------------------------------

    private data class RelativeForms(
        val now: String,
        val secondsAgo: Map<PluralCategory, String>,
        val minutesAgo: Map<PluralCategory, String>,
        val hoursAgo: Map<PluralCategory, String>,
        val daysAgo: Map<PluralCategory, String>,
        val weeksAgo: Map<PluralCategory, String>,
        val monthsAgo: Map<PluralCategory, String>,
        val yearsAgo: Map<PluralCategory, String>,
        val inSeconds: Map<PluralCategory, String>,
        val inMinutes: Map<PluralCategory, String>,
        val inHours: Map<PluralCategory, String>,
        val inDays: Map<PluralCategory, String>,
    )

    private fun forms(
        one: String,
        other: String,
    ): Map<PluralCategory, String> =
        mapOf(
            PluralCategory.ONE to one,
            PluralCategory.OTHER to other,
        )

    private val RELATIVE: Map<String, RelativeForms> =
        mapOf(
            "en" to
                RelativeForms(
                    now = "now",
                    secondsAgo = forms("{n} second ago", "{n} seconds ago"),
                    minutesAgo = forms("{n} minute ago", "{n} minutes ago"),
                    hoursAgo = forms("{n} hour ago", "{n} hours ago"),
                    daysAgo = forms("{n} day ago", "{n} days ago"),
                    weeksAgo = forms("{n} week ago", "{n} weeks ago"),
                    monthsAgo = forms("{n} month ago", "{n} months ago"),
                    yearsAgo = forms("{n} year ago", "{n} years ago"),
                    inSeconds = forms("in {n} second", "in {n} seconds"),
                    inMinutes = forms("in {n} minute", "in {n} minutes"),
                    inHours = forms("in {n} hour", "in {n} hours"),
                    inDays = forms("in {n} day", "in {n} days"),
                ),
            "es" to
                RelativeForms(
                    now = "ahora",
                    secondsAgo = forms("hace {n} segundo", "hace {n} segundos"),
                    minutesAgo = forms("hace {n} minuto", "hace {n} minutos"),
                    hoursAgo = forms("hace {n} hora", "hace {n} horas"),
                    daysAgo = forms("hace {n} día", "hace {n} días"),
                    weeksAgo = forms("hace {n} semana", "hace {n} semanas"),
                    monthsAgo = forms("hace {n} mes", "hace {n} meses"),
                    yearsAgo = forms("hace {n} año", "hace {n} años"),
                    inSeconds = forms("en {n} segundo", "en {n} segundos"),
                    inMinutes = forms("en {n} minuto", "en {n} minutos"),
                    inHours = forms("en {n} hora", "en {n} horas"),
                    inDays = forms("en {n} día", "en {n} días"),
                ),
            "pt" to
                RelativeForms(
                    now = "agora",
                    secondsAgo = forms("há {n} segundo", "há {n} segundos"),
                    minutesAgo = forms("há {n} minuto", "há {n} minutos"),
                    hoursAgo = forms("há {n} hora", "há {n} horas"),
                    daysAgo = forms("há {n} dia", "há {n} dias"),
                    weeksAgo = forms("há {n} semana", "há {n} semanas"),
                    monthsAgo = forms("há {n} mês", "há {n} meses"),
                    yearsAgo = forms("há {n} ano", "há {n} anos"),
                    inSeconds = forms("em {n} segundo", "em {n} segundos"),
                    inMinutes = forms("em {n} minuto", "em {n} minutos"),
                    inHours = forms("em {n} hora", "em {n} horas"),
                    inDays = forms("em {n} dia", "em {n} dias"),
                ),
            "fr" to
                RelativeForms(
                    now = "maintenant",
                    secondsAgo = forms("il y a {n} seconde", "il y a {n} secondes"),
                    minutesAgo = forms("il y a {n} minute", "il y a {n} minutes"),
                    hoursAgo = forms("il y a {n} heure", "il y a {n} heures"),
                    daysAgo = forms("il y a {n} jour", "il y a {n} jours"),
                    weeksAgo = forms("il y a {n} semaine", "il y a {n} semaines"),
                    monthsAgo = forms("il y a {n} mois", "il y a {n} mois"),
                    yearsAgo = forms("il y a {n} an", "il y a {n} ans"),
                    inSeconds = forms("dans {n} seconde", "dans {n} secondes"),
                    inMinutes = forms("dans {n} minute", "dans {n} minutes"),
                    inHours = forms("dans {n} heure", "dans {n} heures"),
                    inDays = forms("dans {n} jour", "dans {n} jours"),
                ),
            "de" to
                RelativeForms(
                    now = "jetzt",
                    secondsAgo = forms("vor {n} Sekunde", "vor {n} Sekunden"),
                    minutesAgo = forms("vor {n} Minute", "vor {n} Minuten"),
                    hoursAgo = forms("vor {n} Stunde", "vor {n} Stunden"),
                    daysAgo = forms("vor {n} Tag", "vor {n} Tagen"),
                    weeksAgo = forms("vor {n} Woche", "vor {n} Wochen"),
                    monthsAgo = forms("vor {n} Monat", "vor {n} Monaten"),
                    yearsAgo = forms("vor {n} Jahr", "vor {n} Jahren"),
                    inSeconds = forms("in {n} Sekunde", "in {n} Sekunden"),
                    inMinutes = forms("in {n} Minute", "in {n} Minuten"),
                    inHours = forms("in {n} Stunde", "in {n} Stunden"),
                    inDays = forms("in {n} Tag", "in {n} Tagen"),
                ),
            "it" to
                RelativeForms(
                    now = "ora",
                    secondsAgo = forms("{n} secondo fa", "{n} secondi fa"),
                    minutesAgo = forms("{n} minuto fa", "{n} minuti fa"),
                    hoursAgo = forms("{n} ora fa", "{n} ore fa"),
                    daysAgo = forms("{n} giorno fa", "{n} giorni fa"),
                    weeksAgo = forms("{n} settimana fa", "{n} settimane fa"),
                    monthsAgo = forms("{n} mese fa", "{n} mesi fa"),
                    yearsAgo = forms("{n} anno fa", "{n} anni fa"),
                    inSeconds = forms("tra {n} secondo", "tra {n} secondi"),
                    inMinutes = forms("tra {n} minuto", "tra {n} minuti"),
                    inHours = forms("tra {n} ora", "tra {n} ore"),
                    inDays = forms("tra {n} giorno", "tra {n} giorni"),
                ),
        )

    /**
     * Relative time for [deltaSeconds] (negative = past): `hace 3 días`,
     * `in 2 hours`. Languages without a table fall back to English forms
     * with the profile's number formatting.
     */
    fun formatRelative(
        deltaSeconds: Long,
        profile: LocaleProfile,
    ): String {
        val language = profile.tag.language
        val table = RELATIVE[language] ?: RELATIVE.getValue("en")
        val magnitude = abs(deltaSeconds)
        if (magnitude < 5) return table.now
        val future = deltaSeconds > 0
        val (value, unitForms) =
            when {
                magnitude < 60 -> magnitude to if (future) table.inSeconds else table.secondsAgo
                magnitude < 3600 -> (magnitude / 60) to if (future) table.inMinutes else table.minutesAgo
                magnitude < 86400 -> (magnitude / 3600) to if (future) table.inHours else table.hoursAgo
                magnitude < 86400 * 7 -> (magnitude / 86400) to if (future) table.inDays else table.daysAgo
                magnitude < 86400 * 30 -> (magnitude / (86400 * 7)) to table.weeksAgo
                magnitude < 86400 * 365 -> (magnitude / (86400 * 30)) to table.monthsAgo
                else -> (magnitude / (86400 * 365)) to table.yearsAgo
            }
        val category = PluralRules.category(language, value.toDouble())
        val template = unitForms[category] ?: unitForms.getValue(PluralCategory.OTHER)
        return template.replace("{n}", formatInteger(value, profile))
    }

    // ---- Durations / timecode ------------------------------------------------

    /** `1:02:03` or `2:03` clock duration for player UI. */
    fun formatDurationClock(
        totalSeconds: Long,
        alwaysHours: Boolean = false,
    ): String {
        require(totalSeconds >= 0) { "duration must be >= 0" }
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0 || alwaysHours) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%d:%02d".format(minutes, seconds)
        }
    }

    /** Millisecond duration as `HH:MM:SS.mmm` (WebVTT style). */
    fun formatDurationMs(totalMs: Long): String {
        require(totalMs >= 0) { "duration must be >= 0" }
        val hours = totalMs / 3_600_000
        val minutes = (totalMs % 3_600_000) / 60_000
        val seconds = (totalMs % 60_000) / 1000
        val millis = totalMs % 1000
        return "%02d:%02d:%02d.%03d".format(hours, minutes, seconds, millis)
    }

    /**
     * Frame-accurate timecode `HH:MM:SS:FF` at [fps]. Drop-frame for
     * 29.97/59.94 is intentionally not faked: non-integer rates use the
     * nominal frame count and the caller declares it.
     */
    fun formatTimecode(
        totalMs: Long,
        fps: Double,
    ): String {
        require(totalMs >= 0) { "timecode must be >= 0" }
        require(fps > 0) { "fps must be positive" }
        val totalFrames = (totalMs * fps / 1000.0).roundToLong()
        val nominalFps = floor(fps + 0.5).toLong().coerceAtLeast(1)
        val frames = totalFrames % nominalFps
        val totalSeconds = totalFrames / nominalFps
        val seconds = totalSeconds % 60
        val minutes = (totalSeconds / 60) % 60
        val hours = totalSeconds / 3600
        return "%02d:%02d:%02d:%02d".format(hours, minutes, seconds, frames)
    }

    /** Parses `HH:MM:SS:FF` at [fps] back to milliseconds. */
    fun parseTimecode(
        timecode: String,
        fps: Double,
    ): Long? {
        val parts = timecode.trim().split(':')
        if (parts.size != 4) return null
        val numbers = parts.map { it.toLongOrNull() ?: return null }
        val nominalFps = floor(fps + 0.5).toLong().coerceAtLeast(1)
        val frames = ((numbers[0] * 60 + numbers[1]) * 60 + numbers[2]) * nominalFps + numbers[3]
        return (frames * 1000.0 / fps).roundToLong()
    }
}

/**
 * Spelled-out numbers for voice scripts (TTS reads digits badly in some
 * engines) and for stylistic captions. English and Spanish, 0..999,999.
 * Other languages return null so the caller keeps digits.
 */
object NumberWords {
    private val EN_ONES =
        listOf(
            "zero",
            "one",
            "two",
            "three",
            "four",
            "five",
            "six",
            "seven",
            "eight",
            "nine",
            "ten",
            "eleven",
            "twelve",
            "thirteen",
            "fourteen",
            "fifteen",
            "sixteen",
            "seventeen",
            "eighteen",
            "nineteen",
        )
    private val EN_TENS =
        listOf(
            "",
            "",
            "twenty",
            "thirty",
            "forty",
            "fifty",
            "sixty",
            "seventy",
            "eighty",
            "ninety",
        )
    private val ES_ONES =
        listOf(
            "cero",
            "uno",
            "dos",
            "tres",
            "cuatro",
            "cinco",
            "seis",
            "siete",
            "ocho",
            "nueve",
            "diez",
            "once",
            "doce",
            "trece",
            "catorce",
            "quince",
            "dieciséis",
            "diecisiete",
            "dieciocho",
            "diecinueve",
            "veinte",
            "veintiuno",
            "veintidós",
            "veintitrés",
            "veinticuatro",
            "veinticinco",
            "veintiséis",
            "veintisiete",
            "veintiocho",
            "veintinueve",
        )
    private val ES_TENS =
        listOf(
            "",
            "",
            "",
            "treinta",
            "cuarenta",
            "cincuenta",
            "sesenta",
            "setenta",
            "ochenta",
            "noventa",
        )
    private val ES_HUNDREDS =
        listOf(
            "",
            "ciento",
            "doscientos",
            "trescientos",
            "cuatrocientos",
            "quinientos",
            "seiscientos",
            "setecientos",
            "ochocientos",
            "novecientos",
        )
    private val ES_HUNDREDS_FEM =
        listOf(
            "",
            "ciento",
            "doscientas",
            "trescientas",
            "cuatrocientas",
            "quinientas",
            "seiscientas",
            "setecientas",
            "ochocientas",
            "novecientas",
        )

    /** Languages with spelled-out numbers. */
    fun supports(language: String): Boolean = language in setOf("en", "es")

    /**
     * Spells [value] in [language]; [feminine] selects Spanish feminine
     * hundreds / `una`. Null when unsupported or out of range.
     */
    fun spell(
        value: Long,
        language: String,
        feminine: Boolean = false,
    ): String? {
        if (value !in 0..999_999) return null
        return when (language) {
            "en" -> spellEnglish(value.toInt())
            "es" -> spellSpanish(value.toInt(), feminine)
            else -> null
        }
    }

    private fun spellEnglish(value: Int): String {
        if (value < 20) return EN_ONES[value]
        if (value < 100) {
            val tens = EN_TENS[value / 10]
            val rest = value % 10
            return if (rest == 0) tens else "$tens-${EN_ONES[rest]}"
        }
        if (value < 1000) {
            val head = "${EN_ONES[value / 100]} hundred"
            val rest = value % 100
            return if (rest == 0) head else "$head ${spellEnglish(rest)}"
        }
        val head = "${spellEnglish(value / 1000)} thousand"
        val rest = value % 1000
        return if (rest == 0) head else "$head ${spellEnglish(rest)}"
    }

    private fun spellSpanish(
        value: Int,
        feminine: Boolean,
    ): String {
        if (value < 30) {
            return when {
                value == 1 && feminine -> "una"
                value == 21 && feminine -> "veintiuna"
                else -> ES_ONES[value]
            }
        }
        if (value < 100) {
            val tens = ES_TENS[value / 10]
            val rest = value % 10
            if (rest == 0) return tens
            val unit = if (rest == 1 && feminine) "una" else ES_ONES[rest]
            return "$tens y $unit"
        }
        if (value == 100) return "cien"
        if (value < 1000) {
            val hundreds = if (feminine) ES_HUNDREDS_FEM else ES_HUNDREDS
            val head = hundreds[value / 100]
            val rest = value % 100
            return if (rest == 0) head else "$head ${spellSpanish(rest, feminine)}"
        }
        val thousands = value / 1000
        val head =
            if (thousands == 1) {
                "mil"
            } else {
                "${spellSpanish(thousands, feminine)} mil"
            }
        val rest = value % 1000
        return if (rest == 0) head else "$head ${spellSpanish(rest, feminine)}"
    }
}
