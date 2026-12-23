package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.BodyLoad
import dev.kyungmin.watchcoach.core.ExerciseHistoryCodec
import dev.kyungmin.watchcoach.core.ExerciseKind
import dev.kyungmin.watchcoach.core.ExerciseLog
import dev.kyungmin.watchcoach.core.LoggedSet
import dev.kyungmin.watchcoach.core.PlannedSetSnapshot
import dev.kyungmin.watchcoach.core.ProgressionDefaults
import dev.kyungmin.watchcoach.core.StatsAnalytics
import dev.kyungmin.watchcoach.core.TrainingLoad
import dev.kyungmin.watchcoach.core.WorkoutLog
import dev.kyungmin.watchcoach.core.WorkoutLogCodec
import dev.kyungmin.watchcoach.core.WorkoutPhase
import dev.kyungmin.watchcoach.core.WorkoutSnapshot
import dev.kyungmin.watchcoach.core.WorkoutSnapshotCodec
import dev.kyungmin.watchcoach.core.WorkoutVolume
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

/**
 * Fixed compatibility fixtures for pre-i18n Korean storage data.
 * Must keep passing through every i18n commit regardless of the active device/app locale.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LegacyKoreanStorageCompatibilityTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun withLocale(locale: Locale, block: () -> Unit) {
        val prev = Locale.getDefault()
        try {
            Locale.setDefault(locale)
            block()
        } finally {
            Locale.setDefault(prev)
        }
    }

    @Test
    fun loadsLegacyKoreanRoutineLibraryAcrossLocales() {
        val legacyJson = """
            {
              "version": 1,
              "customExercises": [
                {
                  "id": "custom_1",
                  "name": "내 커스텀 프레스",
                  "muscles": "가슴, 삼두",
                  "bodyCategory": "가슴",
                  "equipment": "덤벨",
                  "kind": "RESISTANCE",
                  "favorite": true,
                  "pattern": "",
                  "family": ""
                }
              ],
              "routines": [
                {
                  "id": "r_back",
                  "name": "등·이두",
                  "muscles": "등, 이두",
                  "lastPerformed": "3일 전",
                  "lastPerformedEpochDay": 20000,
                  "exercises": [
                    {
                      "exercise": {
                        "id": "lat_pull_down",
                        "name": "랫풀다운",
                        "muscles": "광배근, 이두",
                        "bodyCategory": "등",
                        "equipment": "케이블",
                        "favorite": false,
                        "pattern": "vertical_pull",
                        "family": "lat_pulldown"
                      },
                      "restSeconds": 90,
                      "sets": [
                        {
                          "weightKg": 55.0,
                          "targetReps": 10,
                          "targetDurationSeconds": null,
                          "setType": "NORMAL",
                          "gripType": "노멀",
                          "rpe": "8.5",
                          "restSeconds": null,
                          "setId": "s1",
                          "attemptId": "a1",
                          "identityRequired": true
                        },
                        {
                          "weightKg": 40.0,
                          "targetReps": 12,
                          "targetDurationSeconds": null,
                          "setType": "WARMUP",
                          "gripType": "와이드",
                          "rpe": null,
                          "restSeconds": 60,
                          "setId": "s2",
                          "attemptId": "a2",
                          "identityRequired": true
                        }
                      ]
                    },
                    {
                      "exercise": {
                        "id": "weighted_pull_up",
                        "name": "중량 풀업",
                        "muscles": "광배근, 이두",
                        "bodyCategory": "등",
                        "equipment": "맨몸",
                        "favorite": false,
                        "pattern": "",
                        "family": ""
                      },
                      "restSeconds": 120,
                      "sets": [
                        {
                          "weightKg": 10.0,
                          "targetReps": 8,
                          "targetDurationSeconds": null,
                          "setType": "FAILURE",
                          "gripType": "오버핸드",
                          "rpe": "10",
                          "restSeconds": null,
                          "setId": "s3",
                          "attemptId": "a3",
                          "identityRequired": true
                        }
                      ]
                    }
                  ]
                },
                {
                  "id": "r_empty",
                  "name": "새 루틴",
                  "muscles": "운동을 추가해 주세요",
                  "lastPerformed": "기록 없음",
                  "lastPerformedEpochDay": null,
                  "exercises": []
                },
                {
                  "id": "r_legacy_text_only",
                  "name": "어깨전문",
                  "muscles": "어깨",
                  "lastPerformed": "오늘",
                  "lastPerformedEpochDay": null,
                  "exercises": []
                }
              ]
            }
        """.trimIndent()

        for (locale in listOf(Locale.KOREA, Locale.US, Locale.GERMANY, Locale.JAPAN, Locale.forLanguageTag("pt-BR"))) {
            withLocale(locale) {
                val file = File(temp.root, "routine-${locale.toLanguageTag()}.json")
                file.writeText(legacyJson, Charsets.UTF_8)
                val store = RoutineLibraryStore(file)
                val loaded = store.load().getOrThrow()
                assertNotNull(loaded)
                loaded!!
                assertEquals(1, loaded.customExercises.size)
                assertEquals("내 커스텀 프레스", loaded.customExercises[0].name)
                assertEquals("덤벨", loaded.customExercises[0].equipment)

                assertEquals(3, loaded.routines.size)
                val back = loaded.routines[0]
                assertEquals("등·이두", back.name)
                assertEquals(20000L, back.lastPerformedEpochDay)
                assertEquals(SetType.NORMAL, back.exercises[0].sets[0].setType)
                assertEquals("노멀", back.exercises[0].sets[0].gripType)
                assertEquals(SetType.WARMUP, back.exercises[0].sets[1].setType)
                assertEquals("와이드", back.exercises[0].sets[1].gripType)
                // weighted_pull_up legacy "맨몸" equipment migrates to "기타"
                assertEquals("기타", back.exercises[1].exercise.equipment)
                assertEquals(SetType.FAILURE, back.exercises[1].sets[0].setType)

                val empty = loaded.routines[1]
                assertTrue(empty.exercises.isEmpty())
                assertNull(empty.lastPerformedEpochDay)

                val today = loaded.routines[2]
                assertEquals("오늘", today.lastPerformed)
                assertEquals(0, TrainingLoad.daysAgo(today.lastPerformed))
                assertEquals(3, TrainingLoad.daysAgo(back.lastPerformed))
                assertNull(TrainingLoad.daysAgo(empty.lastPerformed))

                // Round-trip save must succeed and keep internal storage values intact
                assertTrue(store.save(loaded).isSuccess)
                val reloaded = store.load().getOrThrow()!!
                assertEquals(loaded.routines.map { it.id }, reloaded.routines.map { it.id })
                assertEquals("노멀", reloaded.routines[0].exercises[0].sets[0].gripType)
            }
        }
    }

    @Test
    fun legacyWorkoutLogAndExerciseHistoryAndSnapshotDecodeUnderForeignLocales() {
        val logs = listOf(
            WorkoutLog(20001L, "등·이두", 68, 22, 7840.5, sessionId = "sess-1", volumeKnown = true),
            WorkoutLog(20004L, "가슴·삼두", 75, 24, 9120.0, sessionId = "sess-2", volumeKnown = true),
        )
        val encodedLogs = WorkoutLogCodec.encode(logs)

        val history = listOf(
            ExerciseLog(
                exerciseId = "flat_bench",
                epochDay = 20004L,
                sets = listOf(LoggedSet(60.0, 10), LoggedSet(62.5, 8)),
                equipment = "바벨",
                sessionId = "sess-2",
            ),
            ExerciseLog(
                exerciseId = "push_up",
                epochDay = 20004L,
                sets = listOf(LoggedSet(null, 20)),
                equipment = "맨몸",
                sessionId = "sess-2",
            ),
        )
        val encodedHistory = ExerciseHistoryCodec.encode(history)

        val snapshot = WorkoutSnapshot(
            sessionId = "sess-active-1",
            routineId = "r_back",
            exerciseIndex = 0,
            setIndex = 0,
            plannedSets = listOf(
                PlannedSetSnapshot(
                    exerciseIndex = 0,
                    exerciseId = "lat_pull_down",
                    exerciseName = "랫풀다운",
                    setIndex = 0,
                    targetReps = 10,
                    weightKg = 55.0,
                    restSeconds = 90,
                    setType = "NORMAL",
                    gripType = "노멀",
                    equipment = "케이블",
                    exerciseKind = ExerciseKind.RESISTANCE,
                    performedReps = 10,
                    completed = true,
                ),
                PlannedSetSnapshot(
                    exerciseIndex = 1,
                    exerciseId = "push_up",
                    exerciseName = "푸시업",
                    setIndex = 0,
                    targetReps = 15,
                    weightKg = null,
                    restSeconds = 60,
                    setType = "NORMAL",
                    gripType = "노멀",
                    equipment = "맨몸",
                    exerciseKind = ExerciseKind.RESISTANCE,
                    performedReps = 15,
                    completed = true,
                ),
            ),
            performedReps = mapOf("lat_pull_down" to 10, "push_up" to 15),
            phase = WorkoutPhase.WORKING,
            restEndAtMs = 0L,
            pausedRestRemainingMs = 0L,
            paused = false,
            startedAtMs = 1_700_000_000_000L,
            pausedSinceMs = 0L,
            totalPausedMs = 0L,
            lastSequence = 1L,
            lastCompletedSetKey = null,
            captureStates = emptyMap(),
            routineName = "등·이두",
        )
        val encodedSnapshot = WorkoutSnapshotCodec.encode(snapshot)

        for (locale in listOf(Locale.US, Locale.GERMANY, Locale.JAPAN, Locale.forLanguageTag("es-ES"), Locale.forLanguageTag("pt-BR"))) {
            withLocale(locale) {
                val decodedLogs = WorkoutLogCodec.decode(encodedLogs)
                assertEquals(2, decodedLogs.size)
                assertEquals("등·이두", decodedLogs[0].title)
                assertEquals(7840.5, decodedLogs[0].volumeKg, 0.001)

                val decodedHistory = ExerciseHistoryCodec.decode(encodedHistory)
                assertEquals(2, decodedHistory.size)
                assertEquals("바벨", decodedHistory[0].equipment)
                assertEquals("맨몸", decodedHistory[1].equipment)
                assertEquals("기타", targetHistoryEquipment("weighted_pull_up", "맨몸"))

                val decodedSnap = WorkoutSnapshotCodec.decode(encodedSnapshot)
                assertEquals("등·이두", decodedSnap.routineName)
                assertEquals("노멀", decodedSnap.plannedSets[0].gripType)

                // Core calculations using Korean internal keys stay identical under every locale
                val vol = WorkoutVolume.of(decodedSnap.plannedSets)
                assertEquals(550.0, vol.totalKg ?: -1.0, 0.001)

                val muscles = BodyLoad.partWeights("가슴", "chest_press", "flat_bench")
                assertTrue(muscles.containsKey("가슴"))
                assertTrue(muscles.containsKey("삼두"))

                val volumes = StatsAnalytics.volumeByGroup(
                    logs = decodedHistory,
                    bodyOf = { "가슴" },
                    weightsOf = { muscles },
                    today = 20004L,
                    days = 7,
                )
                assertEquals(StatsAnalytics.GROUPS.size, volumes.size)
                assertTrue(volumes[0] > 0.0)

                // Progression increment rules keep working with Korean equipment keys
                assertEquals(50.0, ProgressionDefaults.unifiedRecordWeight(51.0, "머신"), 0.001)
                assertEquals(2.0, ProgressionDefaults.increment("덤벨").kg ?: -1.0, 0.001)
                assertEquals(5.0, ProgressionDefaults.increment("바벨").kg ?: -1.0, 0.001)
            }
        }
    }
}
