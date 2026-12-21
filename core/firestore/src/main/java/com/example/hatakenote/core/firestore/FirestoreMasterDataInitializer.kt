package com.example.hatakenote.core.firestore

import com.example.hatakenote.core.database.dao.PlotDao
import com.example.hatakenote.core.database.entity.toDomain
import com.example.hatakenote.core.domain.repository.FarmRepository
import com.example.hatakenote.core.domain.repository.MasterDataInitializer
import com.example.hatakenote.core.domain.usecase.GenerateRemindersUseCase
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.tasks.await
import kotlinx.datetime.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FirestoreMasterDataInitializer @Inject constructor(
    private val firestore: FirebaseFirestore,
    private val farmRepository: FarmRepository,
    private val plotDao: PlotDao,
    private val generateRemindersUseCase: GenerateRemindersUseCase,
) : MasterDataInitializer {

    override suspend fun initializeIfNeeded() {
        val farmId = farmRepository.getCurrentFarmId().first() ?: return
        initializeForFarm(farmId)
        initializeFertilizersIfNeeded(farmId)
        if (initializeFertilizerSchedulesIfNeeded(farmId)) {
            backfillReminders(farmId)
        }
        migratePlotsFromRoom(farmId)
    }

    suspend fun initializeForFarm(farmId: String) {
        val farmDoc = firestore.collection("farms").document(farmId)

        // 科マスタが存在するかチェック
        val existingFamilies = farmDoc.collection("cropFamilies")
            .limit(1)
            .get()
            .await()

        if (!existingFamilies.isEmpty) return

        // バッチ書き込みでマスタデータを一括投入
        val batch = firestore.batch()

        // 科マスタ
        families.forEach { family ->
            val ref = farmDoc.collection("cropFamilies").document()
            batch.set(ref, family)
        }

        // 作物マスタ
        crops.forEach { crop ->
            val ref = farmDoc.collection("crops").document()
            batch.set(ref, crop)
        }

        // 肥料マスタ
        fertilizers.forEach { fertilizer ->
            val ref = farmDoc.collection("fertilizers").document()
            batch.set(ref, fertilizer)
        }

        // 追肥スケジュール
        fertilizerSchedules.forEach { schedule ->
            val ref = farmDoc.collection("fertilizerSchedules").document()
            batch.set(ref, schedule)
        }

        // 連作相性
        incompatibilities.forEach { incompatibility ->
            val ref = farmDoc.collection("rotationIncompatibilities").document()
            batch.set(ref, incompatibility)
        }

        batch.commit().await()
    }

    /**
     * 肥料マスタが存在しない場合に初期データを投入する。
     * 既存ファーム向けのマイグレーション用。
     */
    private suspend fun initializeFertilizersIfNeeded(farmId: String) {
        val farmDoc = firestore.collection("farms").document(farmId)
        val existingFertilizers = farmDoc.collection("fertilizers")
            .limit(1)
            .get()
            .await()

        if (!existingFertilizers.isEmpty) return

        val batch = firestore.batch()
        fertilizers.forEach { fertilizer ->
            val ref = farmDoc.collection("fertilizers").document()
            batch.set(ref, fertilizer)
        }
        batch.commit().await()
    }

    /**
     * 追肥スケジュールが存在しない場合に初期データを投入する。
     * 既存ファーム向けのマイグレーション用。
     * @return 今回投入した場合は true
     */
    private suspend fun initializeFertilizerSchedulesIfNeeded(farmId: String): Boolean {
        val farmDoc = firestore.collection("farms").document(farmId)
        val existingSchedules = farmDoc.collection("fertilizerSchedules")
            .limit(1)
            .get()
            .await()

        if (!existingSchedules.isEmpty) return false

        val batch = firestore.batch()
        fertilizerSchedules.forEach { schedule ->
            val ref = farmDoc.collection("fertilizerSchedules").document()
            batch.set(ref, schedule)
        }
        batch.commit().await()
        return true
    }

    /**
     * 追肥スケジュール投入前に登録された栽培中の作付けに、リマインダーを後追いで生成する。
     * すでにリマインダーを持つ作付けは対象外。
     */
    private suspend fun backfillReminders(farmId: String) {
        val farmDoc = firestore.collection("farms").document(farmId)

        val plantingIdsWithReminders = farmDoc.collection("reminders")
            .get()
            .await()
            .documents
            .mapNotNull { it.getLong("plantingId") }
            .toSet()

        val activePlantings = farmDoc.collection("plantings")
            .whereEqualTo("isActive", true)
            .get()
            .await()
            .documents

        activePlantings.forEach { doc ->
            val plantingId = doc.getLong("id") ?: return@forEach
            if (plantingId in plantingIdsWithReminders) return@forEach
            val cropId = doc.getLong("cropId") ?: return@forEach
            val plantedDate = doc.getString("plantedDate")
                ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                ?: return@forEach

            generateRemindersUseCase(
                plantingId = plantingId,
                cropId = cropId,
                plantedDate = plantedDate,
            )
        }
    }

    /**
     * Roomの区画データをFirestoreに一回限り移行する。
     * Firestoreのplotsが空かつRoomにデータがある場合のみ実行。
     */
    private suspend fun migratePlotsFromRoom(farmId: String) {
        val farmDoc = firestore.collection("farms").document(farmId)

        // サーバーのみ確認（ローカルキャッシュを無視）
        val existingPlots = farmDoc.collection("plots")
            .limit(1)
            .get(Source.SERVER)
            .await()

        if (!existingPlots.isEmpty) return

        val roomPlots = plotDao.getAll().first()
        if (roomPlots.isEmpty()) return

        val batch = firestore.batch()
        roomPlots.forEach { entity ->
            val plot = entity.toDomain()
            val ref = farmDoc.collection("plots").document()
            batch.set(
                ref, hashMapOf(
                    "id" to plot.id,
                    "name" to plot.name,
                    "side" to plot.side.name,
                    "number" to plot.number,
                    "width" to plot.width,
                    "height" to plot.height,
                )
            )
        }
        batch.commit().await()
    }

    companion object {

        private val families = listOf(
            mapOf("id" to 1L, "name" to "ナス科", "rotationYears" to 4),
            mapOf("id" to 2L, "name" to "アブラナ科", "rotationYears" to 2),
            mapOf("id" to 3L, "name" to "ウリ科", "rotationYears" to 3),
            mapOf("id" to 4L, "name" to "マメ科", "rotationYears" to 4),
            mapOf("id" to 5L, "name" to "ヒガンバナ科", "rotationYears" to 2),
            mapOf("id" to 6L, "name" to "キク科", "rotationYears" to 2),
            mapOf("id" to 7L, "name" to "セリ科", "rotationYears" to 2),
            mapOf("id" to 8L, "name" to "ヒユ科", "rotationYears" to 2),
            mapOf("id" to 9L, "name" to "バラ科", "rotationYears" to 3),
            mapOf("id" to 10L, "name" to "サトイモ科", "rotationYears" to 4),
            mapOf("id" to 11L, "name" to "アオイ科", "rotationYears" to 2),
            mapOf("id" to 12L, "name" to "イネ科", "rotationYears" to 1),
            mapOf("id" to 13L, "name" to "ヒルガオ科", "rotationYears" to 4),
        )

        private val crops = listOf(
            // ナス科
            mapOf("id" to 1L, "name" to "ミニトマト", "familyId" to 1L, "colorHex" to "#E53935", "isActive" to true),
            mapOf("id" to 2L, "name" to "じゃがいも", "familyId" to 1L, "colorHex" to "#8D6E63", "isActive" to true),
            mapOf("id" to 3L, "name" to "ナス", "familyId" to 1L, "colorHex" to "#5E35B1", "isActive" to true),
            mapOf("id" to 4L, "name" to "ピーマン", "familyId" to 1L, "colorHex" to "#4CAF50", "isActive" to true),
            // アブラナ科
            mapOf("id" to 5L, "name" to "大根", "familyId" to 2L, "colorHex" to "#ECEFF1", "isActive" to true),
            mapOf("id" to 6L, "name" to "白菜", "familyId" to 2L, "colorHex" to "#C5E1A5", "isActive" to true),
            mapOf("id" to 7L, "name" to "キャベツ", "familyId" to 2L, "colorHex" to "#81C784", "isActive" to true),
            mapOf("id" to 8L, "name" to "芽キャベツ", "familyId" to 2L, "colorHex" to "#66BB6A", "isActive" to true),
            mapOf("id" to 9L, "name" to "ブロッコリー", "familyId" to 2L, "colorHex" to "#2E7D32", "isActive" to true),
            mapOf("id" to 10L, "name" to "茎ブロッコリー", "familyId" to 2L, "colorHex" to "#388E3C", "isActive" to true),
            mapOf("id" to 11L, "name" to "カブ", "familyId" to 2L, "colorHex" to "#F5F5F5", "isActive" to true),
            mapOf("id" to 12L, "name" to "小松菜", "familyId" to 2L, "colorHex" to "#7CB342", "isActive" to true),
            mapOf("id" to 13L, "name" to "水菜", "familyId" to 2L, "colorHex" to "#9CCC65", "isActive" to true),
            // ウリ科
            mapOf("id" to 14L, "name" to "小玉すいか", "familyId" to 3L, "colorHex" to "#43A047", "isActive" to true),
            mapOf("id" to 15L, "name" to "メロン", "familyId" to 3L, "colorHex" to "#A5D6A7", "isActive" to true),
            mapOf("id" to 16L, "name" to "きゅうり", "familyId" to 3L, "colorHex" to "#66BB6A", "isActive" to true),
            mapOf("id" to 17L, "name" to "かぼちゃ", "familyId" to 3L, "colorHex" to "#FF9800", "isActive" to true),
            // マメ科
            mapOf("id" to 18L, "name" to "枝豆", "familyId" to 4L, "colorHex" to "#8BC34A", "isActive" to true),
            mapOf("id" to 19L, "name" to "そら豆", "familyId" to 4L, "colorHex" to "#689F38", "isActive" to true),
            mapOf("id" to 20L, "name" to "スナップエンドウ", "familyId" to 4L, "colorHex" to "#7CB342", "isActive" to true),
            // ヒガンバナ科
            mapOf("id" to 21L, "name" to "ネギ", "familyId" to 5L, "colorHex" to "#F1F8E9", "isActive" to true),
            mapOf("id" to 22L, "name" to "ニンニク", "familyId" to 5L, "colorHex" to "#FFECB3", "isActive" to true),
            mapOf("id" to 23L, "name" to "玉ねぎ", "familyId" to 5L, "colorHex" to "#FFF8E1", "isActive" to true),
            // キク科
            mapOf("id" to 24L, "name" to "春菊", "familyId" to 6L, "colorHex" to "#AED581", "isActive" to true),
            mapOf("id" to 25L, "name" to "レタス", "familyId" to 6L, "colorHex" to "#C8E6C9", "isActive" to true),
            // セリ科
            mapOf("id" to 26L, "name" to "人参", "familyId" to 7L, "colorHex" to "#FF7043", "isActive" to true),
            // ヒユ科
            mapOf("id" to 27L, "name" to "ほうれん草", "familyId" to 8L, "colorHex" to "#558B2F", "isActive" to true),
            // バラ科
            mapOf("id" to 28L, "name" to "イチゴ", "familyId" to 9L, "colorHex" to "#E91E63", "isActive" to true),
            // サトイモ科
            mapOf("id" to 29L, "name" to "里芋", "familyId" to 10L, "colorHex" to "#795548", "isActive" to true),
            // アオイ科
            mapOf("id" to 30L, "name" to "オクラ", "familyId" to 11L, "colorHex" to "#8BC34A", "isActive" to true),
            // イネ科
            mapOf("id" to 31L, "name" to "とうもろこし", "familyId" to 12L, "colorHex" to "#FFC107", "isActive" to true),
            // ヒルガオ科
            mapOf("id" to 32L, "name" to "さつまいも", "familyId" to 13L, "colorHex" to "#AD1457", "isActive" to true),
        )

        private val fertilizers = listOf(
            mapOf("id" to 1L, "name" to "牛糞", "defaultAmount" to "", "note" to ""),
            mapOf("id" to 2L, "name" to "鶏糞", "defaultAmount" to "", "note" to ""),
            mapOf("id" to 3L, "name" to "油粕", "defaultAmount" to "", "note" to ""),
            mapOf("id" to 4L, "name" to "苦土石灰", "defaultAmount" to "", "note" to ""),
            mapOf("id" to 5L, "name" to "ジャガイモの肥料", "defaultAmount" to "", "note" to ""),
        )

        private const val PER_AREA = "1㎡あたり30g程度"
        private const val PER_AREA_LIGHT = "1㎡あたり20g程度"
        private const val PER_PLANT = "1株あたり10g程度"
        private const val PER_PLANT_FRUIT = "1株あたり15〜20g程度"

        /**
         * 追肥スケジュール（植え付け・種まきからの日数は目安）。
         * さつまいもは追肥不要のため未登録。
         */
        private val fertilizerSchedules = buildList {
            var idCounter = 1L
            fun schedule(cropId: Long, days: Int, note: String, amount: String = PER_AREA) {
                add(
                    mapOf(
                        "id" to idCounter++,
                        "cropId" to cropId,
                        "daysAfterPlanting" to days,
                        "fertilizerType" to "化成肥料",
                        "amount" to amount,
                        "note" to note,
                    )
                )
            }

            // ミニトマト
            schedule(1L, 30, "1段目の実がふくらみ始めた頃", PER_PLANT_FRUIT)
            schedule(1L, 50, "3段目の実がふくらみ始めた頃", PER_PLANT_FRUIT)
            schedule(1L, 70, "以降は2〜3週間おきに様子を見て", PER_PLANT_FRUIT)
            // じゃがいも
            schedule(2L, 30, "芽かきのタイミングで。土寄せも一緒に")
            schedule(2L, 50, "つぼみが付き始めた頃。土寄せも一緒に")
            // ナス
            schedule(3L, 20, "1番果がついた頃", PER_PLANT_FRUIT)
            schedule(3L, 40, "収穫が始まった頃", PER_PLANT_FRUIT)
            schedule(3L, 60, "収穫が続く間は2〜3週間おきに", PER_PLANT_FRUIT)
            schedule(3L, 80, "収穫が続く間は2〜3週間おきに", PER_PLANT_FRUIT)
            schedule(3L, 100, "収穫が続く間は2〜3週間おきに", PER_PLANT_FRUIT)
            schedule(3L, 120, "収穫が続く間は2〜3週間おきに", PER_PLANT_FRUIT)
            // ピーマン
            schedule(4L, 20, "1番果がついた頃", PER_PLANT_FRUIT)
            schedule(4L, 40, "収穫が始まった頃", PER_PLANT_FRUIT)
            schedule(4L, 60, "収穫が続く間は2〜3週間おきに", PER_PLANT_FRUIT)
            schedule(4L, 80, "収穫が続く間は2〜3週間おきに", PER_PLANT_FRUIT)
            schedule(4L, 100, "収穫が続く間は2〜3週間おきに", PER_PLANT_FRUIT)
            schedule(4L, 120, "収穫が続く間は2〜3週間おきに", PER_PLANT_FRUIT)
            // 大根
            schedule(5L, 20, "2回目の間引き後")
            schedule(5L, 35, "最後の間引き後。土寄せも一緒に")
            // 白菜
            schedule(6L, 15, "根付いて葉が伸び始めた頃")
            schedule(6L, 35, "結球が始まる頃")
            // キャベツ
            schedule(7L, 20, "本葉が10枚前後の頃。土寄せも一緒に")
            schedule(7L, 40, "結球が始まる頃")
            // 芽キャベツ
            schedule(8L, 20, "根付いて葉が伸び始めた頃")
            schedule(8L, 40, "茎が伸びてきた頃。土寄せも一緒に")
            schedule(8L, 60, "わき芽が付き始めた頃。以降も収穫が終わるまで月1回程度")
            // ブロッコリー
            schedule(9L, 20, "本葉が10枚前後の頃。土寄せも一緒に")
            schedule(9L, 40, "花蕾が見え始めた頃")
            // 茎ブロッコリー
            schedule(10L, 20, "本葉が10枚前後の頃。土寄せも一緒に")
            schedule(10L, 40, "花蕾が見え始めた頃")
            schedule(10L, 60, "頂花蕾を収穫した後。以降も収穫が続く間は2〜3週間おきに")
            // カブ
            schedule(11L, 20, "最後の間引き後。小カブは基本不要。葉色が薄いときのみ")
            // 小松菜
            schedule(12L, 15, "本葉3〜4枚の頃。生育が良ければ不要")
            // 水菜
            schedule(13L, 20, "間引き後")
            // 小玉すいか
            schedule(14L, 30, "つるが50cmほどに伸びた頃")
            schedule(14L, 50, "実が鶏卵大になった頃")
            // メロン
            schedule(15L, 35, "花が咲き始めた頃。つるの勢いが強ければ不要")
            schedule(15L, 50, "実が鶏卵大になった頃")
            // きゅうり
            schedule(16L, 14, "根付いてつるが伸び始めた頃", PER_PLANT)
            schedule(16L, 28, "収穫が始まった頃", PER_PLANT)
            schedule(16L, 42, "収穫が続く間は2週間おきに", PER_PLANT)
            schedule(16L, 56, "収穫が続く間は2週間おきに", PER_PLANT)
            // かぼちゃ
            schedule(17L, 50, "実がこぶし大になった頃")
            // 枝豆
            schedule(18L, 35, "花が咲き始めた頃。葉色が濃ければ不要", PER_AREA_LIGHT)
            // そら豆（秋まき）
            schedule(19L, 130, "春先（3月ごろ）。土寄せも一緒に")
            schedule(19L, 160, "花が咲き、さやが付き始める頃")
            // スナップエンドウ（秋まき）
            schedule(20L, 120, "春先、つるが伸び始める頃")
            schedule(20L, 150, "花が咲き始めた頃")
            // ネギ
            schedule(21L, 30, "土寄せと一緒に")
            schedule(21L, 60, "土寄せと一緒に")
            schedule(21L, 90, "土寄せと一緒に")
            // ニンニク
            schedule(22L, 75, "年内に1回目")
            schedule(22L, 150, "春先、葉が伸び始める頃。これ以降は与えない")
            // 玉ねぎ
            schedule(23L, 30, "根付いた頃")
            schedule(23L, 100, "止め肥。これ以降は与えない")
            // 春菊
            schedule(24L, 30, "本葉が増えてきた頃")
            schedule(24L, 50, "摘み取り収穫を始めた頃")
            // レタス
            schedule(25L, 20, "根付いて葉が伸び始めた頃")
            // 人参
            schedule(26L, 40, "2回目の間引き後")
            schedule(26L, 50, "最後の間引き後。土寄せも一緒に")
            // ほうれん草
            schedule(27L, 20, "本葉3〜4枚の頃")
            // イチゴ
            schedule(28L, 30, "根付いた頃", PER_AREA_LIGHT)
            schedule(28L, 120, "春先、新しい葉が動き始める頃。与えすぎに注意", PER_AREA_LIGHT)
            // 里芋
            schedule(29L, 50, "本葉が3〜5枚開いた頃。土寄せも一緒に")
            schedule(29L, 75, "2回目の土寄せと一緒に")
            // オクラ
            schedule(30L, 30, "花が咲き始めた頃（直まきは種まき約2か月後）")
            schedule(30L, 45, "収穫が続く間は2週間おきに")
            schedule(30L, 60, "収穫が続く間は2週間おきに")
            schedule(30L, 75, "収穫が続く間は2週間おきに")
            // とうもろこし
            schedule(31L, 30, "草丈がひざくらいの頃。土寄せも一緒に")
            schedule(31L, 50, "雄穂が見え始めた頃")
        }

        private val incompatibilities = buildList {
            var idCounter = 1L
            // 同じ科同士はNG
            listOf(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L, 11L, 12L, 13L).forEach { familyId ->
                add(mapOf("id" to idCounter++, "familyId" to familyId, "incompatibleFamilyId" to familyId))
            }
            // ナス科とウリ科
            add(mapOf("id" to idCounter++, "familyId" to 1L, "incompatibleFamilyId" to 3L))
            add(mapOf("id" to idCounter++, "familyId" to 3L, "incompatibleFamilyId" to 1L))
        }
    }
}
