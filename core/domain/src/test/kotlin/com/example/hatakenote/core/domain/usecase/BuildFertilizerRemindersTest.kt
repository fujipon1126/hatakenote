package com.example.hatakenote.core.domain.usecase

import com.example.hatakenote.core.domain.model.FertilizerSchedule
import kotlinx.datetime.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildFertilizerRemindersTest {

    private val schedules = listOf(
        schedule(daysAfterPlanting = 50, note = "2回目"),
        schedule(daysAfterPlanting = 30, note = "1回目"),
        schedule(daysAfterPlanting = 70, note = "3回目"),
    )

    private fun schedule(daysAfterPlanting: Int, note: String) = FertilizerSchedule(
        cropId = 1,
        daysAfterPlanting = daysAfterPlanting,
        fertilizerType = "化成肥料",
        amount = "1㎡あたり約30g",
        note = note,
    )

    private fun build(
        plantedDate: LocalDate,
        today: LocalDate,
        exclude: Set<Int> = emptySet(),
    ) = buildFertilizerReminders(
        plantingId = 100,
        cropName = "ミニトマト",
        plantedDate = plantedDate,
        schedules = schedules,
        notifyDaysBefore = 5,
        today = today,
        excludeDaysAfterPlanting = exclude,
    )

    @Test
    fun `generates one reminder per schedule in date order`() {
        val reminders = build(plantedDate = LocalDate(2026, 5, 1), today = LocalDate(2026, 5, 1))

        assertEquals(
            listOf(LocalDate(2026, 5, 31), LocalDate(2026, 6, 20), LocalDate(2026, 7, 10)),
            reminders.map { it.scheduledDate },
        )
        assertTrue(reminders.all { it.plantingId == 100L && it.notifyDaysBefore == 5 && !it.isCompleted })
        assertEquals("ミニトマトの追肥", reminders.first().title)
        assertEquals(
            "ミニトマトに追肥をしましょう。\n肥料: 化成肥料\n量: 1㎡あたり約30g\n1回目",
            reminders.first().message,
        )
    }

    @Test
    fun `skips schedules whose date has already passed`() {
        val reminders = build(plantedDate = LocalDate(2026, 5, 1), today = LocalDate(2026, 6, 1))

        assertEquals(
            listOf(LocalDate(2026, 6, 20), LocalDate(2026, 7, 10)),
            reminders.map { it.scheduledDate },
        )
    }

    @Test
    fun `keeps a schedule that falls on today`() {
        val reminders = build(plantedDate = LocalDate(2026, 5, 1), today = LocalDate(2026, 5, 31))

        assertEquals(LocalDate(2026, 5, 31), reminders.first().scheduledDate)
        assertEquals(3, reminders.size)
    }

    @Test
    fun `skips excluded schedules`() {
        val reminders = build(
            plantedDate = LocalDate(2026, 5, 1),
            today = LocalDate(2026, 5, 1),
            exclude = setOf(30),
        )

        assertEquals(
            listOf(LocalDate(2026, 6, 20), LocalDate(2026, 7, 10)),
            reminders.map { it.scheduledDate },
        )
    }
}
