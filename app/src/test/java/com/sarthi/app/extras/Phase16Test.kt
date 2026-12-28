package com.sarthi.app.extras

import com.sarthi.app.gemini.QuotaLevel
import com.sarthi.app.gemini.QuotaMeterHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Phase16Test {

    @get:Rule
    val tempDir = TemporaryFolder()

    @Test
    fun routinesStoreSeedsMatchesTriggerAndCrudWorks() {
        val store = FileRoutinesStore(tempDir.newFile("routines.json").apply { delete() })
        val initial = store.loadRoutines()
        assertTrue(initial.isNotEmpty())
        assertNotNull(store.findByTrigger("Good morning!"))
        assertTrue(store.findByTrigger("Hey NexTera, good morning!") == null)

        val added = store.addRoutine("Study", "study time", "Open Notes")
        assertEquals(initial.size + 1, store.loadRoutines().size)
        assertNotNull(store.findByTrigger("study time"))

        store.deleteRoutine(added.id)
        assertEquals(initial.size, store.loadRoutines().size)
    }

    @Test
    fun remindersStoreSortsCompletesAndDeletes() {
        val store = FileRemindersStore(tempDir.newFile("reminders.json").apply { delete() })
        val r2 = store.addReminder("Later", 2_000L)
        val r1 = store.addReminder("Sooner", 1_000L)

        val loaded = store.loadReminders()
        assertEquals(r1.id, loaded[0].id)
        assertEquals(r2.id, loaded[1].id)

        store.markCompleted(r1.id)
        assertTrue(store.loadReminders().first().isCompleted)

        store.deleteReminder(r2.id)
        assertEquals(1, store.loadReminders().size)
    }

    @Test
    fun quotaMeterLevelsAndShareHelperWorkCorrectly() {
        assertEquals(0.5f, QuotaMeterHelper.fraction(50, 100), 0.001f)
        assertEquals(QuotaLevel.NORMAL, QuotaMeterHelper.level(50, 100))
        assertEquals(QuotaLevel.WARNING, QuotaMeterHelper.level(80, 100))
        assertEquals(QuotaLevel.CRITICAL, QuotaMeterHelper.level(98, 100))

        assertEquals("Title\nhttps://example.com", ShareIntentHelper.formatSharedText("Title", "https://example.com"))
        assertTrue(ShareIntentHelper.isLikelyUrl("https://example.com"))
        assertFalse(ShareIntentHelper.isLikelyUrl("Just plain text"))
    }
}
