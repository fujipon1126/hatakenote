package com.example.hatakenote.feature.crop

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.example.hatakenote.core.domain.model.Crop
import com.example.hatakenote.core.domain.model.CropFamily
import com.example.hatakenote.core.domain.model.FertilizerSchedule
import com.example.hatakenote.core.domain.model.Planting
import com.example.hatakenote.core.domain.model.PlantingPhoto
import com.example.hatakenote.core.domain.repository.CropFamilyRepository
import com.example.hatakenote.core.domain.repository.CropRepository
import com.example.hatakenote.core.domain.repository.FertilizerScheduleRepository
import com.example.hatakenote.core.domain.repository.PlantingPhotoRepository
import com.example.hatakenote.core.domain.repository.PlantingRepository
import com.example.hatakenote.core.domain.repository.PlotRepository
import com.example.hatakenote.core.domain.usecase.GenerateRemindersUseCase
import com.example.hatakenote.feature.crop.navigation.CropDetailRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class PlantingWithPlots(
    val planting: Planting,
    val plotNames: List<String>,
    val photos: List<PlantingPhoto>,
)

data class CropDetailUiState(
    val crop: Crop? = null,
    val family: CropFamily? = null,
    val activePlantings: List<PlantingWithPlots> = emptyList(),
    val pastPlantings: List<PlantingWithPlots> = emptyList(),
    val fertilizerSchedules: List<FertilizerSchedule> = emptyList(),
    val isLoading: Boolean = true,
    val errorMessage: String? = null,
)

@HiltViewModel
class CropDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val cropRepository: CropRepository,
    private val cropFamilyRepository: CropFamilyRepository,
    private val plantingRepository: PlantingRepository,
    private val plotRepository: PlotRepository,
    private val plantingPhotoRepository: PlantingPhotoRepository,
    private val fertilizerScheduleRepository: FertilizerScheduleRepository,
    private val generateRemindersUseCase: GenerateRemindersUseCase,
) : ViewModel() {

    private val route = savedStateHandle.toRoute<CropDetailRoute>()
    private val cropId: Long = route.cropId

    private val _uiState = MutableStateFlow(CropDetailUiState())
    val uiState: StateFlow<CropDetailUiState> = _uiState.asStateFlow()

    init {
        loadCropDetails()
        observeFertilizerSchedules()
    }

    private fun observeFertilizerSchedules() {
        viewModelScope.launch {
            fertilizerScheduleRepository.getByCropId(cropId).collect { schedules ->
                _uiState.update { state ->
                    state.copy(fertilizerSchedules = schedules.sortedBy { it.daysAfterPlanting })
                }
            }
        }
    }

    /**
     * 追肥スケジュールを追加・更新する。[id] が null なら追加。
     */
    fun saveFertilizerSchedule(
        id: Long?,
        daysAfterPlanting: Int,
        fertilizerType: String,
        amount: String,
        note: String,
    ) {
        changeFertilizerSchedules {
            val schedule = FertilizerSchedule(
                id = id ?: 0,
                cropId = cropId,
                daysAfterPlanting = daysAfterPlanting,
                fertilizerType = fertilizerType.trim(),
                amount = amount.trim(),
                note = note.trim(),
            )
            if (id == null) {
                fertilizerScheduleRepository.insert(schedule)
            } else {
                fertilizerScheduleRepository.update(schedule)
            }
        }
    }

    fun deleteFertilizerSchedule(schedule: FertilizerSchedule) {
        changeFertilizerSchedules {
            fertilizerScheduleRepository.delete(schedule)
        }
    }

    private fun changeFertilizerSchedules(change: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                change()
                // 栽培中の作付けの未完了リマインダーを新しいスケジュールで作り直す
                generateRemindersUseCase.regenerateForCrop(cropId)
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = "追肥スケジュールの保存に失敗しました") }
            }
        }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    private fun loadCropDetails() {
        viewModelScope.launch {
            val crop = cropRepository.getById(cropId)
            if (crop == null) {
                _uiState.update { it.copy(isLoading = false) }
                return@launch
            }

            val family = cropFamilyRepository.getById(crop.familyId)
            val allPlantings = plantingRepository.getByCropId(cropId).first()

            val plantingsWithPlots = allPlantings.map { planting ->
                async { resolvePlantingWithPlots(planting) }
            }.awaitAll()

            _uiState.update { state ->
                state.copy(
                    crop = crop,
                    family = family,
                    activePlantings = plantingsWithPlots
                        .filter { it.planting.isActive }
                        .sortedByDescending { it.planting.plantedDate },
                    pastPlantings = plantingsWithPlots
                        .filter { !it.planting.isActive }
                        .sortedByDescending { it.planting.harvestedDate ?: it.planting.plantedDate },
                    isLoading = false,
                )
            }
        }
    }

    private suspend fun resolvePlantingWithPlots(planting: Planting): PlantingWithPlots {
        val plotIds = plantingRepository.getPlotIdsForPlanting(planting.id)
        val plotNames = plotIds.mapNotNull { plotRepository.getById(it)?.name }
        val photos = plantingPhotoRepository.getByPlantingId(planting.id).first()
        return PlantingWithPlots(
            planting = planting,
            plotNames = plotNames,
            photos = photos,
        )
    }

    fun refreshData() {
        loadCropDetails()
    }
}
