package com.sarthi.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KnowledgeStoreTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    @Test
    fun seedsBasicDeveloperProfileWithoutSensitiveDetails() {
        val store = FileKnowledgeStore(tempDir.newFile("knowledge_seed.json").apply { delete() })
        val entries = store.loadEntries()
        val combined = entries.joinToString("\n") { "${it.key}: ${it.value}" }

        assertTrue(combined.contains("Shashank Kumar"))
        assertTrue(combined.contains("Dev Bhoomi Uttarakhand University"))
        assertTrue(combined.contains("Muzaffarpur, Bihar, India"))
        assertTrue(combined.contains("github.com/Shashank028R"))

        // Sensitive private fields (phone numbers / emails) must not be hardcoded in the repository seed.
        assertFalse(Regex("""\b\d{10}\b""").containsMatchIn(combined))
        assertFalse(Regex("""\S+@\S+\.\S+""").containsMatchIn(combined))
    }

    @Test
    fun supportsAddUpdateDeleteAndReset() {
        val file = tempDir.newFile("knowledge_crud.json").apply { delete() }
        val store = FileKnowledgeStore(file)
        val initialCount = store.loadEntries().size

        val added = store.addEntry("Favorite language", "Kotlin")
        assertEquals(initialCount + 1, store.loadEntries().size)

        // Updating same key replaces rather than duplicating.
        store.addEntry("favorite language", "Python and Kotlin")
        assertEquals(initialCount + 1, store.loadEntries().size)
        assertTrue(store.loadEntries().any { it.value == "Python and Kotlin" })

        store.deleteEntry(added.id)
        assertEquals(initialCount, store.loadEntries().size)

        store.addEntry("Temp fact", "Hello")
        val reset = store.resetDefaults()
        assertEquals(initialCount, reset.size)
    }

    @Test
    fun formatterProducesCompactPromptAndRespectsMaxChars() {
        val formatted = KnowledgeFormatter.formatForPrompt(DefaultKnowledge.seedEntries, maxChars = 260)
        assertTrue(formatted.startsWith("Local knowledge base"))
        assertTrue(formatted.length <= 260)
        assertTrue(formatted.contains("Shashank Kumar"))
    }
}
