package com.example.hatakenote.core.firestore

import com.example.hatakenote.core.domain.model.Planting
import com.example.hatakenote.core.domain.repository.FarmRepository
import com.example.hatakenote.core.domain.repository.PlantingRepository
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FirestorePlantingRepository @Inject constructor(
    private val firestore: FirebaseFirestore,
    private val auth: FirebaseAuth,
    private val farmRepository: FarmRepository,
) : PlantingRepository {

    private fun plantingsCollection(farmId: String) =
        firestore.collection("farms").document(farmId).collection("plantings")

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun getAll(): Flow<List<Planting>> {
        return farmRepository.getCurrentFarmId().flatMapLatest { farmId ->
            if (farmId == null) {
                flowOf(emptyList())
            } else {
                plantingsCollection(farmId)
                    .snapshots()
                    .map { snapshot ->
                        snapshot.documents.mapNotNull { doc ->
                            doc.toPlanting()
                        }
                    }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun getActive(): Flow<List<Planting>> {
        return farmRepository.getCurrentFarmId().flatMapLatest { farmId ->
            if (farmId == null) {
                flowOf(emptyList())
            } else {
                plantingsCollection(farmId)
                    .whereEqualTo("isActive", true)
                    .snapshots()
                    .map { snapshot ->
                        snapshot.documents.mapNotNull { doc ->
                            doc.toPlanting()
                        }
                    }
            }
        }
    }

    override suspend fun getById(id: Long): Planting? {
        val farmId = farmRepository.getCurrentFarmId().first() ?: return null
        return plantingsCollection(farmId)
            .whereEqualTo("id", id)
            .get()
            .await()
            .documents
            .firstOrNull()
            ?.toPlanting()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun getByPlotId(plotId: Long): Flow<List<Planting>> {
        return farmRepository.getCurrentFarmId().flatMapLatest { farmId ->
            if (farmId == null) {
                flowOf(emptyList())
            } else {
                plantingsCollection(farmId)
                    .whereArrayContains("plotIds", plotId)
                    .whereEqualTo("isActive", true)
                    .snapshots()
                    .map { snapshot ->
                        snapshot.documents.mapNotNull { doc ->
                            doc.toPlanting()
                        }
                    }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun getByCropId(cropId: Long): Flow<List<Planting>> {
        return farmRepository.getCurrentFarmId().flatMapLatest { farmId ->
            if (farmId == null) {
                flowOf(emptyList())
            } else {
                plantingsCollection(farmId)
                    .whereEqualTo("cropId", cropId)
                    .snapshots()
                    .map { snapshot ->
                        snapshot.documents.mapNotNull { doc ->
                            doc.toPlanting()
                        }
                    }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun getHistoryByPlotId(plotId: Long): Flow<List<Planting>> {
        return farmRepository.getCurrentFarmId().flatMapLatest { farmId ->
            if (farmId == null) {
                flowOf(emptyList())
            } else {
                // 一発読みの消費者（.first()）のみのため、snapshots() ではなく get().await() で確定取得する。
                // snapshots().first() は新規インストール等のコールドキャッシュ時に空のキャッシュ emission を掴んで
                // 即キャンセルし、サーバー同期が完走せず履歴が永続的に空になる不具合があるため。
                flow {
                    val snapshot = plantingsCollection(farmId)
                        .whereArrayContains("plotIds", plotId)
                        .get()
                        .await()
                    emit(snapshot.documents.mapNotNull { doc -> doc.toPlanting() })
                }
            }
        }
    }

    override suspend fun insert(planting: Planting, plotIds: List<Long>): Long {
        val farmId = farmRepository.getCurrentFarmId().first()
            ?: throw IllegalStateException("No farm selected")

        val newId = System.currentTimeMillis()
        val now = Clock.System.now().toEpochMilliseconds()
        val plantingData = hashMapOf(
            "id" to newId,
            "cropId" to planting.cropId,
            "plantedDate" to planting.plantedDate.toString(),
            "harvestedDate" to planting.harvestedDate?.toString(),
            "note" to planting.note,
            "isActive" to planting.isActive,
            "plotIds" to plotIds,
            "updatedAt" to now,
            "updatedBy" to auth.currentUser?.uid,
        )

        plantingsCollection(farmId).add(plantingData).await()
        return newId
    }

    override suspend fun update(planting: Planting, plotIds: List<Long>) {
        val farmId = farmRepository.getCurrentFarmId().first()
            ?: throw IllegalStateException("No farm selected")

        val snapshot = plantingsCollection(farmId)
            .whereEqualTo("id", planting.id)
            .get()
            .await()

        val docRef = snapshot.documents.firstOrNull()?.reference
            ?: throw IllegalStateException("Planting not found")

        docRef.update(
            mapOf(
                "cropId" to planting.cropId,
                "plantedDate" to planting.plantedDate.toString(),
                "harvestedDate" to planting.harvestedDate?.toString(),
                "note" to planting.note,
                "isActive" to planting.isActive,
                "plotIds" to plotIds,
                "updatedAt" to Clock.System.now().toEpochMilliseconds(),
                "updatedBy" to auth.currentUser?.uid,
            )
        ).await()
    }

    override suspend fun harvest(plantingId: Long, harvestedDate: LocalDate, isFinal: Boolean) {
        val farmId = farmRepository.getCurrentFarmId().first()
            ?: throw IllegalStateException("No farm selected")

        val snapshot = plantingsCollection(farmId)
            .whereEqualTo("id", plantingId)
            .get()
            .await()

        val docRef = snapshot.documents.firstOrNull()?.reference
            ?: throw IllegalStateException("Planting not found")

        val now = Clock.System.now().toEpochMilliseconds()
        val userId = auth.currentUser?.uid
        if (isFinal) {
            docRef.update(
                mapOf(
                    "harvestedDate" to harvestedDate.toString(),
                    "isActive" to false,
                    "updatedAt" to now,
                    "updatedBy" to userId,
                )
            ).await()
            // 栽培が終わったので、未完了のリマインダーは不要
            deleteReminders(farmId, plantingId, pendingOnly = true)
        } else {
            docRef.update(
                mapOf(
                    "harvestedDate" to harvestedDate.toString(),
                    "updatedAt" to now,
                    "updatedBy" to userId,
                )
            ).await()
        }
    }

    override suspend fun delete(planting: Planting) {
        val farmId = farmRepository.getCurrentFarmId().first()
            ?: throw IllegalStateException("No farm selected")

        val snapshot = plantingsCollection(farmId)
            .whereEqualTo("id", planting.id)
            .get()
            .await()

        snapshot.documents.firstOrNull()?.reference?.delete()?.await()
        deleteReminders(farmId, planting.id, pendingOnly = false)
    }

    private suspend fun deleteReminders(farmId: String, plantingId: Long, pendingOnly: Boolean) {
        val reminders = firestore.collection("farms").document(farmId).collection("reminders")
            .whereEqualTo("plantingId", plantingId)
            .get()
            .await()
            .documents
            .filter { !pendingOnly || it.getBoolean("isCompleted") != true }

        if (reminders.isEmpty()) return

        val batch = firestore.batch()
        reminders.forEach { batch.delete(it.reference) }
        batch.commit().await()
    }

    override suspend fun getPlotIdsForPlanting(plantingId: Long): List<Long> {
        val farmId = farmRepository.getCurrentFarmId().first() ?: return emptyList()

        val snapshot = plantingsCollection(farmId)
            .whereEqualTo("id", plantingId)
            .get()
            .await()

        val data = snapshot.documents.firstOrNull()?.data ?: return emptyList()
        return readPlotIds(data)
    }

    private fun com.google.firebase.firestore.DocumentSnapshot.toPlanting(): Planting? {
        return try {
            val data = this.data ?: return null
            Planting(
                id = (data["id"] as? Number)?.toLong() ?: return null,
                cropId = (data["cropId"] as? Number)?.toLong() ?: return null,
                plantedDate = (data["plantedDate"] as? String)?.let { LocalDate.parse(it) }
                    ?: return null,
                harvestedDate = (data["harvestedDate"] as? String)?.let { LocalDate.parse(it) },
                note = data["note"] as? String,
                isActive = data["isActive"] as? Boolean ?: true,
                updatedAt = (data["updatedAt"] as? Number)?.toLong()?.let { Instant.fromEpochMilliseconds(it) }
                    ?: Instant.fromEpochMilliseconds(0),
                updatedBy = data["updatedBy"] as? String,
                plotIds = readPlotIds(data),
            )
        } catch (e: Exception) {
            null
        }
    }

    private fun readPlotIds(data: Map<String, Any?>): List<Long> {
        val raw = data["plotIds"] as? List<*> ?: return emptyList()
        return raw.mapNotNull { (it as? Number)?.toLong() }
    }
}
