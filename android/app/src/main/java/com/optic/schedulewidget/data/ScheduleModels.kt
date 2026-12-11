package com.optic.schedulewidget.data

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
    val end: String
)

data class SchedulePayload(
    val group: String,
    val timezone: String,
    val updatedAt: String,
    val sourceStatus: String,
    val days: Map<Int, List<LessonItem>>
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

    fun fromJson(raw: String): SchedulePayload {
        val obj = JSONObject(raw)
        val daysObj = obj.getJSONObject("days")
        val daysMap = mutableMapOf<Int, List<LessonItem>>()
        for (day in 1..7) {
            val arr = daysObj.optJSONArray(day.toString())
            val list = mutableListOf<LessonItem>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.getJSONObject(i)
                    list.add(
                        LessonItem(
                            index = item.optInt("index", i + 1),
                            subject = item.optString("subject", ""),
                            teacher = item.optString("teacher", ""),
                            room = item.optString("room", ""),
                            start = item.optString("start", "00:00"),
                            end = item.optString("end", "00:00")
                        )
                    )
                }
            }
            daysMap[day] = list.sortedBy { it.start }
        }
        return SchedulePayload(
            group = obj.optString("group", "default"),
            timezone = obj.optString("timezone", "Europe/Moscow"),
            updatedAt = obj.optString("updated_at", ""),
            sourceStatus = obj.optString("source_status", "unknown"),
            days = daysMap
        )
    }

    fun computeStatus(payload: SchedulePayload, now: LocalDateTime = LocalDateTime.now()): BellStatus {
        val dayLessons = payload.days[now.dayOfWeek.value].orEmpty()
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
