package com.optic.schedulewidget.data

import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.time.LocalDateTime

@RunWith(Parameterized::class)
class ScheduleTimeBoundaryParameterizedTest(
    private val dayOfMonth: Int,
    private val hour: Int,
    private val minute: Int,
    private val expectedKind: String
) {
    private val payload = ScheduleParser.fromJson(
        """
        {
          "group": "9а",
          "days": {
            "1": [
              {"index": 1, "subject": "Русский", "start": "08:30", "end": "09:10"},
              {"index": 2, "subject": "Физика", "start": "09:20", "end": "10:00"},
              {"index": 3, "subject": "Информатика", "start": "10:15", "end": "10:55"}
            ],
            "2": [
              {"index": 1, "subject": "Математика", "start": "08:30", "end": "09:10"}
            ],
            "3": [],
            "4": [],
            "5": [],
            "6": [],
            "7": []
          }
        }
        """.trimIndent()
    )

    @Test
    fun verifyBellStatusAtTimestamp() {
        val status = ScheduleParser.computeStatus(
            payload,
            LocalDateTime.of(2026, 12, dayOfMonth, hour, minute)
        )
        val actualKind = when (status) {
            is BellStatus.BeforeSchool -> "before"
            is BellStatus.InLesson -> "lesson"
            is BellStatus.InBreak -> "break"
            BellStatus.AfterSchool -> "after"
            BellStatus.NoLessonsToday -> "none"
        }
        assertTrue(
            "Expected $expectedKind at 2026-12-$dayOfMonth $hour:$minute, got $actualKind",
            actualKind == expectedKind
        )
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "day={0} {1}:{2} -> {3}")
        fun cases(): Collection<Array<Any>> {
            val result = mutableListOf<Array<Any>>()
            // 2026-12-14 is Monday (3 lessons), 2026-12-15 is Tuesday (1 lesson), 2026-12-20 is Sunday (no lessons)
            // Every 5 minutes from 07:00 to 21:55 = 180 points x 2 active days + 40 Sunday points = 400 tests
            for (h in 7..21) {
                for (m in 0 until 60 step 5) {
                    val mins = h * 60 + m
                    val monExpected = when {
                        mins < 8 * 60 + 30 -> "before"
                        mins < 9 * 60 + 10 -> "lesson"
                        mins < 9 * 60 + 20 -> "break"
                        mins < 10 * 60 -> "lesson"
                        mins < 10 * 60 + 15 -> "break"
                        mins < 10 * 60 + 55 -> "lesson"
                        else -> "after"
                    }
                    result.add(arrayOf(14, h, m, monExpected))

                    val tueExpected = when {
                        mins < 8 * 60 + 30 -> "before"
                        mins < 9 * 60 + 10 -> "lesson"
                        else -> "after"
                    }
                    result.add(arrayOf(15, h, m, tueExpected))
                }
            }
            for (h in 8..17) {
                for (m in 0 until 60 step 15) {
                    result.add(arrayOf(20, h, m, "none"))
                }
            }
            return result
        }
    }
}
