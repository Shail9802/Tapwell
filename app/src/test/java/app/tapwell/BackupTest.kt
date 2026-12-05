package app.tapwell

import java.time.ZoneOffset
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupTest {
    private val zone = ZoneOffset.UTC
    private val now = 1_796_443_543_321L // 2026-12-05 UTC
    private val today = "2026-12-05"
    private fun tags(vararg pairs: Pair<String, String>) = JSONObject(mapOf(*pairs)).toString()
    private fun log(id: String, time: Long = now - 60_000) =
        HabitLogEntry(id, "WATER", "Water", time, 0, 250, HabitLogSource.NFC, "Desk")

    @Test fun backupsCopyOnlyAllowlistedKeys() {
        val values = backupValues(
            mapOf("locks" to setOf("com.instagram.android"), "google_user" to "{}", "sync_state" to "{}",
                "pass_com.instagram.android_wall" to 5L, "WATER_goal" to 3000, "habit_logs" to "[]", "tag_WATER_list" to tags("a" to "Desk")),
            mapOf("age" to 24, "start" to 5L, "nights" to "[]")
        )
        assertEquals(setOf("locks", "WATER_goal", "habit_logs", "tag_WATER_list", "sleep:age", "sleep:nights"), values.keys)
    }

    @Test fun encodingRoundTripsTypesAndRejectsBadInput() {
        val file = BackupFile(now, "Phone", "3.3.0", mapOf("locks" to setOf("a.b"), "WATER_due" to now, "WATER_goal" to 3000,
            "reminder_chime" to true, "WATER_day" to today, "tag_FOCUS_list" to tags("x" to "Key ring")))
        assertEquals(file, decodeBackup(encodeBackup(file)))
        // No reminder scheduled is stored as a zero due time and must still restore.
        assertEquals(0L, decodeBackup(encodeBackup(file.copy(values = mapOf("WATER_due" to 0L)))).values["WATER_due"])
        val badRange = encodeBackup(file.copy(values = mapOf("WATER_goal" to 0)))
        assertTrue(runCatching { decodeBackup(badRange) }.isFailure)
        assertTrue(runCatching { decodeBackup("""{"format":"other","version":1}""") }.isFailure)
        // Keys outside the allowlist (e.g. a forged unlock deadline) are dropped, never applied.
        val forged = JSONObject(encodeBackup(file)).apply {
            getJSONObject("values").put("pass_x_wall", JSONObject().put("type", "long").put("value", 1))
        }.toString()
        assertFalse("pass_x_wall" in decodeBackup(forged).values)
    }

    @Test fun mergeCombinesHistoryWithoutDoubleCounting() {
        val phone = mapOf<String, Any>("habit_logs" to encodeHabitLogs(listOf(log("a"))), "WATER_day" to today, "WATER_logged" to 500,
            "activity_2026-12-04" to """{"WATER":{"HABIT_DONE":3}}""")
        val backup = mapOf<String, Any>("habit_logs" to encodeHabitLogs(listOf(log("a"), log("b", now - 120_000))),
            "WATER_day" to today, "WATER_logged" to 750, "WATER_due" to now + 1, "activity_2026-12-04" to """{"WATER":{"HABIT_DONE":5,"HABIT_EARLY":1}}""")
        val plan = planRestore(phone, backup, setOf(BackupPart.HISTORY), RestoreMode.MERGE, emptyMap(), now, zone)
        assertEquals(listOf("a", "b"), decodeHabitLogs(plan.edits["habit_logs"] as String).map { it.id })
        assertEquals(750, plan.edits["WATER_logged"])
        val counts = JSONObject(plan.edits["activity_2026-12-04"] as String).getJSONObject("WATER")
        assertEquals(5, counts.getInt("HABIT_DONE"))
        assertEquals(1, counts.getInt("HABIT_EARLY"))
        // A later phone total is kept; yesterday's backup progress is ignored.
        val ahead = planRestore(phone + ("WATER_logged" to 1000), backup, setOf(BackupPart.HISTORY), RestoreMode.MERGE, emptyMap(), now, zone)
        assertFalse("WATER_logged" in ahead.edits)
        // A backup counter from another day is ignored; only the drinks it brings for today count.
        val stale = planRestore(emptyMap(), backup + ("WATER_day" to "2026-12-01"), setOf(BackupPart.HISTORY), RestoreMode.MERGE, emptyMap(), now, zone)
        assertEquals(500, stale.edits["WATER_logged"])
    }

    @Test fun mergedDrinksFromBothCopiesAddUpInTodaysTotal() {
        // Two drinks on the phone and two different drinks in the backup, all today.
        val phone = mapOf<String, Any>("habit_logs" to encodeHabitLogs(listOf(log("a", now - 4_000_000), log("b", now - 3_000_000))),
            "WATER_day" to today, "WATER_logged" to 500, "activity_$today" to """{"WATER":{"HABIT_DONE":2,"HABIT_NFC_SCAN":2,"HABIT_REMINDER":3}}""")
        val backup = mapOf<String, Any>("habit_logs" to encodeHabitLogs(listOf(log("c", now - 2_000_000),
                log("d", now - 1_000_000).copy(source = HabitLogSource.WIDGET, tagLabel = null, early = true))),
            "WATER_day" to today, "WATER_logged" to 500, "activity_$today" to """{"WATER":{"HABIT_DONE":2,"HABIT_NFC_SCAN":1}}""")
        val plan = planRestore(phone, backup, setOf(BackupPart.HISTORY), RestoreMode.MERGE, emptyMap(), now, zone)
        assertEquals(1000, plan.edits["WATER_logged"])
        val counts = JSONObject(plan.edits["activity_$today"] as String).getJSONObject("WATER")
        assertEquals(4, counts.getInt("HABIT_DONE"))
        assertEquals(3, counts.getInt("HABIT_NFC_SCAN"))
        assertEquals(1, counts.getInt("HABIT_EARLY"))
        assertEquals(3, counts.getInt("HABIT_REMINDER"))
        // Restoring the same backup again adds nothing and changes no counter.
        val again = planRestore(phone + plan.edits.mapValues { it.value!! }, backup, setOf(BackupPart.HISTORY), RestoreMode.MERGE,
            emptyMap(), now, zone)
        assertTrue(again.edits.isEmpty())
    }

    @Test fun restoredWaterIsNeverQueuedForExportAgain() {
        val pending = WaterEvent("w1", now - 1000, 0, 250, pending = true)
        val plan = planRestore(emptyMap(), mapOf("water_events" to encodeWaterEvents(listOf(pending))),
            setOf(BackupPart.HISTORY), RestoreMode.REPLACE, emptyMap(), now, zone)
        assertFalse(decodeWaterEvents(plan.edits["water_events"] as String).single().pending)
    }

    @Test fun conflictsFollowTheUsersChoicesAndFocusAppsAreNeverRemoved() {
        val phone = mapOf<String, Any>("locks" to setOf("a"), "WATER_goal" to 3000, "quiet_hours_start" to 1350,
            "tag_WATER_list" to tags("t1" to "Desk"))
        val backup = mapOf<String, Any>("locks" to setOf("b"), "WATER_goal" to 2000, "quiet_hours_start" to 1320,
            "tag_WATER_list" to tags("t2" to "Kitchen"))
        val parts = setOf(BackupPart.SETTINGS, BackupPart.TAGS)
        val conflicts = restoreConflicts(phone, backup, parts)
        assertEquals(setOf("habit:WATER", "quiet", "tags:WATER"), conflicts.map { it.group }.toSet())
        val plan = planRestore(phone, backup, parts, RestoreMode.MERGE,
            mapOf("habit:WATER" to ConflictChoice.BACKUP, "quiet" to ConflictChoice.PHONE), now, zone)
        assertEquals(2000, plan.edits["WATER_goal"])
        assertFalse("quiet_hours_start" in plan.edits)
        assertEquals(setOf("a", "b"), plan.edits["locks"])
        assertEquals(mapOf("t1" to "Desk", "t2" to "Kitchen"), decodeTagList(plan.edits["tag_WATER_list"] as String))
        // Replace still keeps this phone's Focus apps.
        val replaced = planRestore(phone, backup, parts, RestoreMode.REPLACE, emptyMap(), now, zone)
        assertEquals(setOf("a", "b"), replaced.edits["locks"])
        assertEquals(mapOf("t2" to "Kitchen"), decodeTagList(replaced.edits["tag_WATER_list"] as String))
    }

    @Test fun tagsOnlyRestoreSkipsMissingHabitsAndTagsUsedElsewhere() {
        val custom = "123e4567-e89b-12d3-a456-426614174000"
        val phone = mapOf<String, Any>("tag_FOCUS_list" to tags("shared" to "Key ring"), "WATER_goal" to 3000)
        val backup = mapOf<String, Any>("tag_WATER_list" to tags("shared" to "Old", "t2" to "Desk"),
            "${custom}_tag_list" to tags("t3" to "Book"), "WATER_goal" to 1000)
        val plan = planRestore(phone, backup, setOf(BackupPart.TAGS), RestoreMode.MERGE, emptyMap(), now, zone)
        assertEquals(mapOf("t2" to "Desk"), decodeTagList(plan.edits["tag_WATER_list"] as String))
        assertNull(plan.edits["${custom}_tag_list"])
        assertFalse("WATER_goal" in plan.edits)
    }
}
