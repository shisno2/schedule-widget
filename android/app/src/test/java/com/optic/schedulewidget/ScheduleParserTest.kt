package com.optic.schedulewidget.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class ScheduleParserTest {

    private val sampleJson = """
        {
          "group": "9а",
          "timezone": "Europe/Moscow",
          "updated_at": "2026-12-12T00:00:00Z",
          "source_status": "live",
          "days": {
            "1": [
              {"index": 2, "subject": "Физика", "teacher": "Иванов", "room": "26", "start": "09:20", "end": "10:00"},
              {"index": 1, "subject": "Русский", "teacher": "Петрова", "room": "12", "start": "08:30", "end": "09:10"},
              {"index": 3, "subject": "Информатика", "teacher": "Сидоров", "room": "108", "start": "10:15", "end": "10:55"}
            ],
            "2": [
              {"index": 1, "subject": "Математика", "teacher": "Смирнова", "room": "204", "start": "08:30", "end": "09:10"}
            ],
            "3": [],
            "4": [],
            "5": [],
            "6": [],
            "7": []
          }
        }
    """.trimIndent()

    @Test
    fun `01 fromJson parses group and metadata`() {
        val payload = ScheduleParser.fromJson(sampleJson)
        assertEquals("9а", payload.group)
        assertEquals("live", payload.sourceStatus)
    }

    @Test
    fun `02 fromJson sorts lessons chronologically`() {
        val payload = ScheduleParser.fromJson(sampleJson)
        val monday = payload.days[1].orEmpty()
        assertEquals(3, monday.size)
        assertEquals("Русский", monday[0].subject)
        assertEquals("Физика", monday[1].subject)
        assertEquals("Информатика", monday[2].subject)
    }

    @Test
    fun `03 computeStatus returns BeforeSchool before first lesson`() {
        val payload = ScheduleParser.fromJson(sampleJson)
        val status = ScheduleParser.computeStatus(payload, LocalDateTime.of(2026, 12, 14, 8, 10))
        assertTrue(status is BellStatus.BeforeSchool)
        val before = status as BellStatus.BeforeSchool
        assertEquals(20L, before.minutesToFirst)
        assertEquals("Русский", before.firstLesson.subject)
    }

    @Test
    fun `04 computeStatus clamps BeforeSchool minimum to 1 minute`() {
        val payload = ScheduleParser.fromJson(sampleJson)
        val status = ScheduleParser.computeStatus(payload, LocalDateTime.of(2026, 12, 14, 8, 29, 30))
        assertTrue(status is BellStatus.BeforeSchool)
        assertEquals(1L, (status as BellStatus.BeforeSchool).minutesToFirst)
    }

    @Test
    fun `05 computeStatus returns InLesson at exact start time`() {
        val payload = ScheduleParser.fromJson(sampleJson)
        val status = ScheduleParser.computeStatus(payload, LocalDateTime.of(2026, 12, 14, 8, 30))
        assertTrue(status is BellStatus.InLesson)
        val inLesson = status as BellStatus.InLesson
        assertEquals("Русский", inLesson.lesson.subject)
        assertEquals(40L, inLesson.minutesLeft)
        assertEquals("Физика", inLesson.nextLesson?.subject)
    }

    @Test
    fun `06 computeStatus returns InLesson mid-lesson`() {
        val payload = ScheduleParser.fromJson(sampleJson)
        val status = ScheduleParser.computeStatus(payload, LocalDateTime.of(2026, 12, 14, 10, 37))
        assertTrue(status is BellStatus.InLesson)
        val inLesson = status as BellStatus.InLesson
        assertEquals("Информатика", inLesson.lesson.subject)
        assertEquals(18L, inLesson.minutesLeft)
        assertNull(inLesson.nextLesson)
    }

    @Test
    fun `07 computeStatus returns InBreak at exact end of previous lesson`() {
        val payload = ScheduleParser.fromJson(sampleJson)
        val status = ScheduleParser.computeStatus(payload, LocalDateTime.of(2026, 12, 14, 9, 10))
        assertTrue(status is BellStatus.InBreak)
        val brk = status as BellStatus.InBreak
        assertEquals(10L, brk.minutesToNext)
        assertEquals("Физика", brk.nextLesson.subject)
    }

    @Test
    fun `08 computeStatus returns InBreak between second and third lesson`() {
        val payload = ScheduleParser.fromJson(sampleJson)
        val status = ScheduleParser.computeStatus(payload, LocalDateTime.of(2026, 12, 14, 10, 5))
        assertTrue(status is BellStatus.InBreak)
        val brk = status as BellStatus.InBreak
        assertEquals(10L, brk.minutesToNext)
        assertEquals("Информатика", brk.nextLesson.subject)
    }

    @Test
    fun `09 computeStatus returns AfterSchool at exact end of last lesson`() {
        val payload = ScheduleParser.fromJson(sampleJson)
        val status = ScheduleParser.computeStatus(payload, LocalDateTime.of(2026, 12, 14, 10, 55))
        assertTrue(status is BellStatus.AfterSchool)
    }

    @Test
    fun `10 computeStatus returns AfterSchool late evening`() {
        val payload = ScheduleParser.fromJson(sampleJson)
        val status = ScheduleParser.computeStatus(payload, LocalDateTime.of(2026, 12, 14, 21, 0))
        assertTrue(status is BellStatus.AfterSchool)
    }

    @Test
    fun `11 computeStatus returns NoLessonsToday on empty weekday`() {
        val payload = ScheduleParser.fromJson(sampleJson)
        val status = ScheduleParser.computeStatus(payload, LocalDateTime.of(2026, 12, 16, 10, 0))
        assertTrue(status is BellStatus.NoLessonsToday)
    }

    @Test
    fun `12 computeStatus returns NoLessonsToday on Sunday`() {
        val payload = ScheduleParser.fromJson(sampleJson)
        val status = ScheduleParser.computeStatus(payload, LocalDateTime.of(2026, 12, 20, 12, 0))
        assertTrue(status is BellStatus.NoLessonsToday)
    }

    @Test
    fun `13 computeStatus works for Tuesday single lesson`() {
        val payload = ScheduleParser.fromJson(sampleJson)
        val status = ScheduleParser.computeStatus(payload, LocalDateTime.of(2026, 12, 15, 8, 50))
        assertTrue(status is BellStatus.InLesson)
        assertEquals(20L, (status as BellStatus.InLesson).minutesLeft)
    }

    @Test
    fun `14 fromJson skips missing days gracefully`() {
        val minimal = """{"days":{"1":[]}}"""
        val payload = ScheduleParser.fromJson(minimal)
        assertEquals("default", payload.group)
        assertTrue(payload.days[4].orEmpty().isEmpty())
    }

    @Test
    fun `15 computeStatus skips malformed lesson time without crashing`() {
        val badTime = """
            {"days":{"1":[{"index":1,"subject":"Broken","start":"bad","end":"bad"}]}}
        """.trimIndent()
        val payload = ScheduleParser.fromJson(badTime)
        val status = ScheduleParser.computeStatus(payload, LocalDateTime.of(2026, 12, 14, 9, 0))
        assertTrue(status is BellStatus.AfterSchool)
    }
}
