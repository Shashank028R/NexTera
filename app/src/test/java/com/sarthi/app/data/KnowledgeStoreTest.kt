package com.sarthi.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KnowledgeStoreTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    @Test
    fun defaultSeedIsEmptyForPublicRelease() {
        val store = FileKnowledgeStore(tempDir.newFile("knowledge_seed.json").apply { delete() })
        assertTrue(DefaultKnowledge.seedEntries.isEmpty())
        assertTrue(store.loadEntries().isEmpty())
    }

    @Test
    fun supportsAddUpdateDeleteAndReset() {
        val file = tempDir.newFile("knowledge_crud.json").apply { delete() }
        val store = FileKnowledgeStore(file)
        assertEquals(0, store.loadEntries().size)

        val added = store.addEntry("Favorite language", "Kotlin")
        assertEquals(1, store.loadEntries().size)

        // Updating same key replaces rather than duplicating.
        store.addEntry("favorite language", "Python and Kotlin")
        assertEquals(1, store.loadEntries().size)
        assertTrue(store.loadEntries().any { it.value == "Python and Kotlin" })

        store.deleteEntry(added.id)
        assertEquals(0, store.loadEntries().size)

        store.addEntry("Temp fact", "Hello")
        val reset = store.resetDefaults()
        assertEquals(0, reset.size)
    }

    @Test
    fun formatterProducesCompactPromptAndRespectsMaxChars() {
        val sample = listOf(
            KnowledgeEntry("1", "Role", "Android developer"),
            KnowledgeEntry("2", "Project", "NexTera personal assistant app with voice and actions"),
            KnowledgeEntry("3", "Extra", "This very long entry should be truncated cleanly when exceeding the prompt budget"),
        )
        val formatted = KnowledgeFormatter.formatForPrompt(sample, maxChars = 150)
        assertTrue(formatted.startsWith("Local knowledge base"))
        assertTrue(formatted.length <= 150)
        assertTrue(formatted.contains("Android developer"))
        assertEquals("", KnowledgeFormatter.formatForPrompt(emptyList()))
    }
}
