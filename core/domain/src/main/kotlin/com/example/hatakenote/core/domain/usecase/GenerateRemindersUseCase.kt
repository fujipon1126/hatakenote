package com.example.hatakenote.core.domain.usecase

import com.example.hatakenote.core.domain.model.FertilizerSchedule
import com.example.hatakenote.core.domain.model.Reminder
import com.example.hatakenote.core.domain.repository.AppSettingsRepository
import com.example.hatakenote.core.domain.repository.CropRepository
import com.example.hatakenote.core.domain.repository.FertilizerScheduleRepository
import com.example.hatakenote.core.domain.repository.PlantingRepository
import com.example.hatakenote.core.domain.repository.ReminderRepository
import kotlinx.coroutines.flow.first
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus
import kotlinx.datetime.todayIn
import javax.inject.Inject

/**
 * 作付けに対して、FertilizerScheduleマスターデータから
 * 追肥リマインダーを自動生成するUseCase
 */
class GenerateRemindersUseCase @Inject constructor(
    private val fertilizerScheduleRepository: FertilizerScheduleRepository,
    private val reminderRepository: ReminderRepository,
    private val cropRepository: CropRepository,
    private val appSettingsRepository: AppSettingsRepository,
    private val plantingRepository: PlantingRepository,
) {
    /**
     * 指定された作付けに対してリマインダーを自動生成する。
     * 予定日がすでに過ぎているものは生成しない。
     */
    suspend operator fun invoke(
        plantingId: Long,
        cropId: Long,
        plantedDate: LocalDate,
        today: LocalDate = Clock.System.todayIn(TimeZone.currentSystemDefault()),
    ) {
        generate(plantingId, cropId, plantedDate, today, excludeDaysAfterPlanting = emptySet())
    }

    /**
     * 作付けの作物・植え付け日が変更されたときにリマインダーを作り直す。
     * 作物が同じ場合、完了済みのリマインダーは残し、その回の追肥は再生成しない。
     */
    suspend fun regenerate(
        plantingId: Long,
        cropId: Long,
        plantedDate: LocalDate,
        previousCropId: Long,
        previousPlantedDate: LocalDate,
        today: LocalDate = Clock.System.todayIn(TimeZone.currentSystemDefault()),
    ) {
        if (cropId == previousCropId && plantedDate == previousPlantedDate) return

        replaceReminders(
            plantingId = plantingId,
            cropId = cropId,
            plantedDate = plantedDate,
            previousPlantedDate = previousPlantedDate,
            keepCompleted = cropId == previousCropId,
            today = today,
        )
    }

    /**
     * 作物の追肥スケジュールが編集されたときに、その作物の栽培中の作付けの
     * 未完了リマインダーを作り直す。完了済みのリマインダーは残す。
     */
    suspend fun regenerateForCrop(
        cropId: Long,
        today: LocalDate = Clock.System.todayIn(TimeZone.currentSystemDefault()),
    ) {
        plantingRepository.getByCropId(cropId).first()
            .filter { it.isActive }
            .forEach { planting ->
                replaceReminders(
                    plantingId = planting.id,
                    cropId = cropId,
                    plantedDate = planting.plantedDate,
                    previousPlantedDate = planting.plantedDate,
                    keepCompleted = true,
                    today = today,
                )
            }
    }

    private suspend fun replaceReminders(
        plantingId: Long,
        cropId: Long,
        plantedDate: LocalDate,
        previousPlantedDate: LocalDate,
        keepCompleted: Boolean,
        today: LocalDate,
    ) {
        val existing = reminderRepository.getByPlantingId(plantingId).first()

        // 完了済みの回（植え付けからの日数で照合）は再生成しない
        val completedOffsets = if (keepCompleted) {
            existing.filter { it.isCompleted }
                .map { previousPlantedDate.daysUntil(it.scheduledDate) }
                .toSet()
        } else {
            emptySet()
        }

        existing
            .filter { !keepCompleted || !it.isCompleted }
            .forEach { reminderRepository.delete(it) }

        generate(plantingId, cropId, plantedDate, today, completedOffsets)
    }

    private suspend fun generate(
        plantingId: Long,
        cropId: Long,
        plantedDate: LocalDate,
        today: LocalDate,
        excludeDaysAfterPlanting: Set<Int>,
    ) {
        val schedules = fertilizerScheduleRepository.getByCropId(cropId).first()
        val crop = cropRepository.getById(cropId)

        if (schedules.isEmpty() || crop == null) {
            return
        }

        val notifyDaysBefore = appSettingsRepository.getSettings().first().reminderNotifyDaysBefore

        buildFertilizerReminders(
            plantingId = plantingId,
            cropName = crop.name,
            plantedDate = plantedDate,
            schedules = schedules,
            notifyDaysBefore = notifyDaysBefore,
            today = today,
            excludeDaysAfterPlanting = excludeDaysAfterPlanting,
        ).forEach { reminderRepository.insert(it) }
    }
}

/**
 * 追肥スケジュールからリマインダーを組み立てる。
 * 予定日が [today] より前のもの、[excludeDaysAfterPlanting] に含まれる回は除外する。
 */
fun buildFertilizerReminders(
    plantingId: Long,
    cropName: String,
    plantedDate: LocalDate,
    schedules: List<FertilizerSchedule>,
    notifyDaysBefore: Int,
    today: LocalDate,
    excludeDaysAfterPlanting: Set<Int> = emptySet(),
): List<Reminder> = schedules
    .sortedBy { it.daysAfterPlanting }
    .filter { it.daysAfterPlanting !in excludeDaysAfterPlanting }
    .mapNotNull { schedule ->
        val scheduledDate = plantedDate.plus(schedule.daysAfterPlanting, DateTimeUnit.DAY)
        if (scheduledDate < today) return@mapNotNull null

        Reminder(
            plantingId = plantingId,
            scheduledDate = scheduledDate,
            notifyDaysBefore = notifyDaysBefore,
            title = "${cropName}の追肥",
            message = buildReminderMessage(
                cropName = cropName,
                fertilizerType = schedule.fertilizerType,
                amount = schedule.amount,
                note = schedule.note,
            ),
            isCompleted = false,
        )
    }

private fun buildReminderMessage(
    cropName: String,
    fertilizerType: String,
    amount: String,
    note: String,
): String {
    val sb = StringBuilder()
    sb.append("${cropName}に追肥をしましょう。\n")
    sb.append("肥料: $fertilizerType\n")
    if (amount.isNotBlank()) {
        sb.append("量: $amount")
    }
    if (note.isNotBlank()) {
        sb.append("\n$note")
    }
    return sb.toString().trim()
}
