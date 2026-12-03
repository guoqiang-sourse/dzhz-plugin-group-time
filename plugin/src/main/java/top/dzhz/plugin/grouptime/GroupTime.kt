package top.dzhz.plugin.grouptime

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.UUID

internal const val MINUTES_PER_DAY = 24 * 60
internal const val MAX_RANGES_PER_DAY = 8
internal const val MAX_DAYS = 14
internal const val MAX_MEMBERS = 32
internal const val MAX_MEETINGS = 12
internal const val MAX_NAME = 20
internal const val MAX_TITLE = 30

internal data class Meeting(val id: UUID, val title: String, val start: LocalDate, val days: Int) {
    val end: LocalDate get() = start.plusDays(days.toLong() - 1)
}

internal data class TimeRange(val day: Int, val start: Int, val end: Int) {
    init {
        require(day in 0 until MAX_DAYS && start >= 0 && start < end && end <= MINUTES_PER_DAY) {
            "结束时间必须晚于开始时间。跨午夜的时段请拆到两天。"
        }
    }
    val duration get() = end - start
}

internal fun normalize(ranges: List<TimeRange>): List<TimeRange> = buildList {
    for (range in ranges.sortedWith(compareBy<TimeRange> { it.day }.thenBy { it.start })) {
        val last = lastOrNull()
        if (last != null && last.day == range.day && range.start <= last.end) {
            this[lastIndex] = last.copy(end = maxOf(last.end, range.end))
        } else add(range)
    }
}

internal data class Ballot(val meeting: UUID, val member: UUID, val name: String, val ranges: List<TimeRange>)
internal data class Group(
    val meeting: Meeting,
    val ownMember: UUID,
    val ballots: List<Ballot> = emptyList(),
    val online: OnlineAccess? = null,
) {
    fun put(ballot: Ballot): Group {
        require(ballot.meeting == meeting.id) { "这份应答码属于另一个小组。" }
        val ranges = normalize(ballot.ranges)
        require(ranges.all { it.day < meeting.days }) { "应答码里的日期或时段无效。" }
        require(ranges.groupingBy { it.day }.eachCount().values.all { it <= MAX_RANGES_PER_DAY }) {
            "一天最多填写 ${MAX_RANGES_PER_DAY} 段不相连的时间。"
        }
        val validated = ballot.copy(ranges = ranges)
        val existing = ballots.indexOfFirst { it.member == ballot.member }
        if (existing >= 0) {
            val next = ballots.toMutableList()
            next[existing] = validated
            return copy(ballots = next)
        }
        require(ballots.size < MAX_MEMBERS) { "这个小组最多收集 ${MAX_MEMBERS} 份应答。" }
        return copy(ballots = ballots + validated)
    }
}
internal data class FreeWindow(val day: Int, val fromMinute: Int, val toMinute: Int, val available: List<Ballot>) {
    val count get() = available.size
    val duration get() = toMinute - fromMinute
}
internal data class Availability(val unanimous: List<FreeWindow>, val bestPartial: List<FreeWindow>)

internal fun availability(group: Group, minimumMinutes: Int): Availability {
    require(minimumMinutes in 1..MINUTES_PER_DAY)
    data class Edge(var starts: Long = 0, var ends: Long = 0)
    val windows = buildList {
        repeat(group.meeting.days) { day ->
            val edges = sortedMapOf<Int, Edge>()
            group.ballots.forEachIndexed { index, ballot ->
                val bit = 1L shl index
                for (range in ballot.ranges) {
                    if (range.day != day) continue
                    val opening = edges.getOrPut(range.start) { Edge() }
                    opening.starts = opening.starts or bit
                    val closing = edges.getOrPut(range.end) { Edge() }
                    closing.ends = closing.ends or bit
                }
            }
            val points = edges.keys.toList()
            var active = 0L
            val segments = edges.values.map { edge ->
                active = (active and edge.ends.inv()) or edge.starts
                active
            }
            for (start in 0 until segments.lastIndex) {
                var available = segments[start]
                for (end in start until segments.lastIndex) {
                    available = available and segments[end]
                    if (available == 0L) break
                    if (points[end + 1] - points[start] < minimumMinutes) continue
                    // A cohort can stay together through changes in everyone else's availability.
                    if (start > 0 && (segments[start - 1] and available) == available) continue
                    if ((segments[end + 1] and available) == available) continue
                    val members = group.ballots.filterIndexed { index, _ -> (available and (1L shl index)) != 0L }
                    add(FreeWindow(day, points[start], points[end + 1], members))
                }
            }
        }
    }
    val order = compareByDescending<FreeWindow> { it.count }
        .thenByDescending { it.duration }.thenBy { it.day }.thenBy { it.fromMinute }
    val unanimous = windows.filter { it.count == group.ballots.size }.sortedWith(order)
    val partial = windows.filter { it.count in 1 until group.ballots.size }
    val best = partial.maxOfOrNull { it.count }
    return Availability(unanimous, partial.filter { it.count == best }.sortedWith(order))
}

internal fun parseTime(text: String): Int {
    val match = Regex("""([0-9]{1,2})[:：]([0-9]{2})""").matchEntire(text.trim())
        ?: throw IllegalArgumentException("时间请填成 09:15 这样的格式。")
    val hour = match.groupValues[1].toInt()
    val minute = match.groupValues[2].toInt()
    require(minute in 0..59 && (hour in 0..23 || hour == 24 && minute == 0)) {
        "时间应在 00:00 到 24:00 之间。"
    }
    return hour * 60 + minute
}

internal fun timeText(minutes: Int) =
    (minutes / 60).toString().padStart(2, '0') + ":" + (minutes % 60).toString().padStart(2, '0')
internal fun dateText(date: LocalDate): String =
    date.format(DateTimeFormatter.ofPattern("M/d")) + " 周" + "一二三四五六日"[date.dayOfWeek.value - 1]
