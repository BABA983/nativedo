package io.github.baba983.nativedo.topic

import org.jsoup.nodes.Element
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * The dates an author wrote as moments (`span.discourse-local-date`), said on the reader's clock.
 *
 * The rules are the web's (discourse-local-dates' `local-date-builder.js`): a date with a time moves
 * to the reader's zone, one without stays the author's own day; near days are named unless the
 * author asked for a format; a zone that is not the reader's is named after the date.
 */
internal object DiscourseDates {
    private const val DATE = "YYYY年M月D日"
    private const val TIME = "HH:mm"

    /** moment.js's format tokens; anything else in a format stands for itself. */
    private val TOKENS = Regex("""\[([^\]]*)]|LLLL|LLL|LL|LTS|LT|L|llll|lll|ll|l|YYYY|YY|MMMM|MMM|MM|M|DD|D|dddd|ddd|dd|HH|H|hh|h|mm|m|ss|s|A|a|zz?|ZZ?""")
    private val COMPOSED = mapOf(
        "LT" to TIME, "LTS" to "HH:mm:ss", "L" to "YYYY/MM/DD", "LL" to DATE, "LLL" to "$DATE $TIME",
        "LLLL" to "${DATE}dddd $TIME", "l" to "YYYY/M/D", "ll" to DATE, "lll" to "$DATE $TIME",
        "llll" to "${DATE}dddd $TIME",
    )

    fun localize(body: Element, now: Instant = Instant.now(), reader: ZoneId = ZoneId.systemDefault()) {
        var before: Element? = null
        for (span in body.select("span.discourse-local-date")) {
            val from = before?.takeIf {
                span.attr("data-range") == "to" && it.attr("data-range") == "from" && it.parent() === span.parent()
            }
            before = span
            // One the app cannot read keeps the text the site wrote for clients without a clock.
            runCatching { say(span, from, now, reader) }.getOrNull()?.let { span.text(it) }
        }
    }

    private fun say(span: Element, from: Element?, now: Instant, reader: ZoneId): String {
        val time = span.attr("data-time")
        val author = zone(span.attr("data-timezone")) ?: ZoneId.of("UTC")
        val asked = zone(span.attr("data-displayed-timezone"))
        val shown = asked ?: if (time.isEmpty()) author else reader
        val at = next(momentOf(span, author), span.attr("data-recurring"), now)

        if (span.hasAttr("data-countdown")) {
            return if (at.toInstant() <= now) "日期已过" else remaining(Duration.between(now, at.toInstant()))
        }
        val there = at.withZoneSameInstant(shown)
        val here = at.withZoneSameInstant(reader)
        val away = there.offset != here.offset
        val suffix = if (away) " (${shown.id.substringAfter('/').replace('_', ' ')})" else ""
        val named = if (span.hasAttr("data-calendar")) span.attr("data-calendar") == "on" else !span.hasAttr("data-format")
        if (named && from != null && time.isNotEmpty() && from.hasAttr("data-time")) {
            val start = momentOf(from, zone(from.attr("data-timezone")) ?: ZoneId.of("UTC"))
            if (start.withZoneSameInstant(shown).toLocalDate() == there.toLocalDate()) return format(there, TIME) + suffix
        }
        if (named && !away) {
            val day = when (ChronoUnit.DAYS.between(now.atZone(reader).toLocalDate(), here.toLocalDate())) {
                -1L -> "昨天"
                0L -> "今天"
                1L -> "明天"
                else -> null
            }
            if (day != null) return if (time.isEmpty()) day else day + " " + format(here, TIME)
        }
        val pattern = span.attr("data-format").ifEmpty { if (time.isEmpty()) "LL" else "LLL" }
        return format(there, pattern) + suffix
    }

    private fun zone(name: String): ZoneId? = name.takeIf { it.isNotEmpty() }?.let { runCatching { ZoneId.of(it) }.getOrNull() }

    private fun momentOf(span: Element, author: ZoneId): ZonedDateTime = ZonedDateTime.of(
        LocalDate.parse(span.attr("data-date")),
        span.attr("data-time").ifEmpty { "00:00" }.let { LocalTime.parse(it) },
        author,
    )

    /** The first time a repeating date ("2.weeks") comes round after [now]; others stay as written. */
    private fun next(first: ZonedDateTime, every: String, now: Instant): ZonedDateTime {
        if (every.isEmpty() || first.toInstant() >= now) return first
        val count = every.substringBefore('.').toLong().coerceAtLeast(1)
        val unit = when (every.substringAfter('.').trimEnd('s')) {
            "year" -> ChronoUnit.YEARS
            "quarter" -> return next(first, "${count * 3}.months", now)
            "month" -> ChronoUnit.MONTHS
            "week" -> ChronoUnit.WEEKS
            "day" -> ChronoUnit.DAYS
            "hour" -> ChronoUnit.HOURS
            else -> ChronoUnit.MINUTES
        }
        var times = unit.between(first, now.atZone(first.zone)) / count
        while (first.plus(times * count, unit).toInstant() < now) times++
        return first.plus(times * count, unit)
    }

    private fun remaining(left: Duration): String {
        val minutes = (left.seconds + 30) / 60
        val hours = (minutes + 30) / 60
        return when {
            minutes < 1 -> "不到 1 分钟"
            minutes < 60 -> "$minutes 分钟"
            hours < 24 -> "$hours 小时"
            else -> "${(hours + 12) / 24} 天"
        }
    }

    private fun format(at: ZonedDateTime, pattern: String): String = TOKENS.replace(pattern) { match ->
        when (val token = match.value) {
            in COMPOSED -> format(at, COMPOSED.getValue(token))
            "YYYY", "YY", "MM", "M", "HH", "H", "hh", "h", "mm", "m", "ss", "s" ->
                at.format(DateTimeFormatter.ofPattern(token.replace('Y', 'y'), Locale.ROOT))
            "DD", "D" -> at.format(DateTimeFormatter.ofPattern(token.lowercase(), Locale.ROOT))
            "MMMM", "MMM" -> "${at.monthValue}月"
            "dddd" -> "星期" + weekday(at.dayOfWeek)
            "ddd" -> "周" + weekday(at.dayOfWeek)
            "dd" -> weekday(at.dayOfWeek)
            "A", "a" -> if (at.hour < 12) "上午" else "下午"
            "z", "zz" -> at.zone.id
            "Z", "ZZ" -> at.offset.id
            else -> match.groupValues[1]
        }
    }

    private fun weekday(day: DayOfWeek) = "一二三四五六日"[day.value - 1].toString()
}
