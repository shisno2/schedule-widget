package com.optic.schedulewidget.data

import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

data class LessonItem(
    val index: Int,
    val subject: String,
    val teacher: String,
    val room: String,
    val start: String,
    val end: String,
    val isChanged: Boolean = false,
    val isCanceled: Boolean = false
)

data class UpcomingDay(
    val date: String,
    val displayDate: String,
    val weekday: Int,
    val weekdayShort: String,
    val hasChanges: Boolean,
    val lessons: List<LessonItem>
)

data class SchedulePayload(
    val group: String,
    val timezone: String,
    val updatedAt: String,
    val sourceStatus: String,
    val days: Map<Int, List<LessonItem>>,
    val upcomingDays: List<UpcomingDay> = emptyList()
)

sealed class BellStatus {
    data class InLesson(
        val lesson: LessonItem,
        val minutesLeft: Long,
        val nextLesson: LessonItem?
    ) : BellStatus()

    data class InBreak(
        val minutesToNext: Long,
        val nextLesson: LessonItem
    ) : BellStatus()

    data class BeforeSchool(
        val minutesToFirst: Long,
        val firstLesson: LessonItem
    ) : BellStatus()

    data object AfterSchool : BellStatus()
    data object NoLessonsToday : BellStatus()
}

object ScheduleParser {
    private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    private fun parseLessonsArray(arr: JSONArray?): List<LessonItem> {
        if (arr == null) return emptyList()
        val list = mutableListOf<LessonItem>()
        for (i in 0 until arr.length()) {
            val item = arr.getJSONObject(i)
            list.add(
                LessonItem(
                    index = item.optInt("index", i + 1),
                    subject = item.optString("subject", ""),
                    teacher = item.optString("teacher", ""),
                    room = item.optString("room", ""),
                    start = item.optString("start", "00:00"),
                    end = item.optString("end", "00:00"),
                    isChanged = item.optBoolean("is_changed", false),
                    isCanceled = item.optBoolean("is_canceled", false)
                )
            )
        }
        return list.sortedBy { it.start }
    }

    fun fromJson(raw: String): SchedulePayload {
        val obj = JSONObject(raw)
        val daysObj = obj.getJSONObject("days")
        val daysMap = mutableMapOf<Int, List<LessonItem>>()
        for (day in 1..7) {
            daysMap[day] = parseLessonsArray(daysObj.optJSONArray(day.toString()))
        }

        val upcomingArr = obj.optJSONArray("upcoming_days")
        val upcomingList = mutableListOf<UpcomingDay>()
        if (upcomingArr != null) {
            for (i in 0 until upcomingArr.length()) {
                val u = upcomingArr.getJSONObject(i)
                upcomingList.add(
                    UpcomingDay(
                        date = u.optString("date", ""),
                        displayDate = u.optString("display_date", ""),
                        weekday = u.optInt("weekday", 1),
                        weekdayShort = u.optString("weekday_short", ""),
                        hasChanges = u.optBoolean("has_changes", false),
                        lessons = parseLessonsArray(u.optJSONArray("lessons"))
                    )
                )
            }
        }

        return SchedulePayload(
            group = obj.optString("group", "default"),
            timezone = obj.optString("timezone", "Europe/Moscow"),
            updatedAt = obj.optString("updated_at", ""),
            sourceStatus = obj.optString("source_status", "unknown"),
            days = daysMap,
            upcomingDays = upcomingList
        )
    }

    fun computeStatus(payload: SchedulePayload, now: LocalDateTime = LocalDateTime.now()): BellStatus {
        val isoDate = now.toLocalDate().toString()
        val matchedUpcoming = payload.upcomingDays.firstOrNull { it.date == isoDate }
        val dayLessons = (matchedUpcoming?.lessons ?: payload.days[now.dayOfWeek.value].orEmpty())
            .filter { !it.isCanceled }
        if (dayLessons.isEmpty()) return BellStatus.NoLessonsToday

        val currentTime = now.toLocalTime()
        for (i in dayLessons.indices) {
            val lesson = dayLessons[i]
            val start = runCatching { LocalTime.parse(lesson.start, timeFormatter) }.getOrNull() ?: continue
            val end = runCatching { LocalTime.parse(lesson.end, timeFormatter) }.getOrNull() ?: continue

            if (currentTime.isBefore(start)) {
                val mins = Duration.between(currentTime, start).toMinutes().coerceAtLeast(1)
                return if (i == 0) {
                    BellStatus.BeforeSchool(mins, lesson)
                } else {
                    BellStatus.InBreak(mins, lesson)
                }
            }
            if (!currentTime.isBefore(start) && currentTime.isBefore(end)) {
                val mins = Duration.between(currentTime, end).toMinutes().coerceAtLeast(1)
                val next = dayLessons.getOrNull(i + 1)
                return BellStatus.InLesson(lesson, mins, next)
            }
        }
        return BellStatus.AfterSchool
    }
}
