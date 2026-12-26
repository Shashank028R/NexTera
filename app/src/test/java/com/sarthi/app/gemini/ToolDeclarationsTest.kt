package com.sarthi.app.gemini

import com.sarthi.app.safety.AgentAction
import com.sarthi.app.safety.ScrollDirection
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolDeclarationsTest {

    @Test
    fun declaresAllToolsIncludingScreenshotAndHighlight() {
        val decls = ToolDeclarations.buildToolsJson()[0]
            .jsonObject["functionDeclarations"]!!
            .jsonArray
        val names = decls.map { it.jsonObject["name"]!!.jsonPrimitive.content }.toSet()

        assertEquals(ToolDeclarations.allToolNames, names)
        assertTrue(names.contains("read_notifications"))
        assertTrue(names.contains("web_search"))
        assertTrue(names.contains("call_contact"))
        assertTrue(names.contains("screenshot"))
        assertTrue(names.contains("highlight"))
        assertTrue(names.contains("tap"))
        assertTrue(names.contains("done"))
    }

    @Test
    fun parsesValidAndInvalidToolArguments() {
        assertEquals(AgentAction.ReadScreen, ToolDeclarations.parseAction("read_screen", buildJsonObject {}))
        assertEquals(AgentAction.ReadNotifications, ToolDeclarations.parseAction("read_notifications", buildJsonObject {}))
        assertEquals(
            AgentAction.WebSearch("weather in Delhi"),
            ToolDeclarations.parseAction("web_search", buildJsonObject { put("query", "weather in Delhi") }),
        )
        assertEquals(
            AgentAction.CallContact("Mom"),
            ToolDeclarations.parseAction("call_contact", buildJsonObject { put("target", "Mom") }),
        )
        assertEquals(AgentAction.Tap(4), ToolDeclarations.parseAction("tap", buildJsonObject { put("id", 4) }))
        assertNull(ToolDeclarations.parseAction("tap", buildJsonObject { put("id", 0) }))
        assertEquals(
            AgentAction.TypeText(3, "VLC"),
            ToolDeclarations.parseAction("type_text", buildJsonObject { put("id", 3); put("text", "VLC") }),
        )
        assertEquals(
            AgentAction.Scroll(1, ScrollDirection.DOWN),
            ToolDeclarations.parseAction("scroll", buildJsonObject { put("id", 1); put("dir", "down") }),
        )
        assertNull(ToolDeclarations.parseAction("scroll", buildJsonObject { put("id", 1); put("dir", "diag") }))
        assertEquals(
            AgentAction.OpenApp("YouTube"),
            ToolDeclarations.parseAction("open_app", buildJsonObject { put("name", "YouTube") }),
        )
        assertEquals(
            AgentAction.Done("Dark theme is ON"),
            ToolDeclarations.parseAction("done", buildJsonObject { put("summary", "Dark theme is ON") }),
        )
        assertNull(ToolDeclarations.parseAction("unknown_tool", buildJsonObject {}))
    }
}
