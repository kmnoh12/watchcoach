package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.TrainingLoad
import dev.kyungmin.watchcoach.phone.ui.WeekDayUi
import dev.kyungmin.watchcoach.phone.ui.WeekUi
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** The home screen's Monday-first weeks, built one at a time from records that are already loaded. */
internal class HomeWeeks(records: List<WorkoutRecord>, private val today: LocalDate) {
    private val byDate = records.groupBy { LocalDate.parse(it.date) }
    private val monday = mondayOf(today)

    /** Back to the week of the first recorded workout, and at least to last week. */
    val weeksBack: Int = byDate.keys.minOrNull()
        ?.let { ChronoUnit.WEEKS.between(mondayOf(it), monday).toInt() }?.coerceAtLeast(1) ?: 1

    /** 0 is the current week, 1 last week, and so on. */
    fun week(weeksAgo: Int): WeekUi {
        val start = monday.minusWeeks(weeksAgo.toLong())
        var count = 0
        val days = listOf("월", "화", "수", "목", "금", "토", "일").mapIndexed { index, label ->
            val date = start.plusDays(index.toLong())
            val records = byDate[date]
            count += records?.size ?: 0
            val load = records?.sumOf { TrainingLoad.score(it.minutes, it.sets) }?.coerceAtMost(TrainingLoad.MAX_SCORE)
            WeekDayUi(label, load, date == today, date.isAfter(today))
        }
        val label = when (weeksAgo) {
            0 -> "이번 주"
            1 -> "지난주"
            else -> start.plusDays(6).let { end -> "${start.monthValue}.${start.dayOfMonth}–${end.monthValue}.${end.dayOfMonth}" }
        }
        return WeekUi(label, days, count)
    }

    private fun mondayOf(date: LocalDate) = date.minusDays((date.dayOfWeek.value - 1).toLong())
}
