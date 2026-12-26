package com.sarthi.app.access

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenReaderTest {

    private fun node(
        className: String = "android.widget.TextView",
        text: String? = null,
        desc: String? = null,
        bounds: ScreenBounds = ScreenBounds(0, 0, 100, 50),
        visible: Boolean = true,
        clickable: Boolean = false,
        editable: Boolean = false,
        scrollable: Boolean = false,
        password: Boolean = false,
        children: List<RawScreenNode> = emptyList(),
    ) = RawScreenNode(
        className = className,
        text = text,
        contentDescription = desc,
        bounds = bounds,
        isVisible = visible,
        isClickable = clickable,
        isEditable = editable,
        isScrollable = scrollable,
        isPassword = password,
        children = children,
    )

    @Test
    fun filtersInvisibleZeroBoundsAndEmptyContainers() {
        val reader = ScreenReader()
        val root = node(
            className = "android.widget.FrameLayout",
            bounds = ScreenBounds(0, 0, 1080, 2400),
            children = listOf(
                node(text = "Hidden", visible = false),
                node(text = "ZeroWidth", bounds = ScreenBounds(10, 10, 10, 50)),
                node(className = "android.widget.LinearLayout", bounds = ScreenBounds(0, 0, 500, 500)),
                node(
                    className = "android.widget.EditText",
                    desc = "Search settings",
                    bounds = ScreenBounds(40, 120, 1040, 260),
                    clickable = true,
                    editable = true,
                ),
                node(
                    className = "android.widget.Button",
                    text = "Wi-Fi",
                    bounds = ScreenBounds(40, 300, 1040, 440),
                    clickable = true,
                ),
                node(
                    className = "androidx.recyclerview.widget.RecyclerView",
                    bounds = ScreenBounds(0, 280, 1080, 2200),
                    scrollable = true,
                ),
            ),
        )

        val dump = reader.read(
            listOf(
                RawScreenWindow(
                    packageName = "com.android.settings",
                    isApplication = true,
                    isFocused = true,
                    isActive = true,
                    root = root,
                ),
            ),
        )

        assertEquals("com.android.settings", dump.foregroundPackage)
        assertNull(dump.truncated)
        assertEquals(3, dump.nodes.size)

        assertEquals(1, dump.nodes[0].id)
        assertEquals("EditText", dump.nodes[0].className)
        assertEquals("Search settings", dump.nodes[0].desc)
        assertEquals(listOf(40, 120, 1040, 260), dump.nodes[0].bounds)
        assertEquals(true, dump.nodes[0].clickable)
        assertEquals(true, dump.nodes[0].editable)

        assertEquals(2, dump.nodes[1].id)
        assertEquals("Button", dump.nodes[1].className)
        assertEquals("Wi-Fi", dump.nodes[1].text)
        assertEquals(true, dump.nodes[1].clickable)

        assertEquals(3, dump.nodes[2].id)
        assertEquals("RecyclerView", dump.nodes[2].className)
        assertEquals(true, dump.nodes[2].scrollable)
    }

    @Test
    fun redactsPasswordTextAndMatchingContentDescription() {
        val reader = ScreenReader()
        val secret = "SuperSecret!98765"
        val root = node(
            className = "android.widget.FrameLayout",
            children = listOf(
                node(
                    className = "android.widget.EditText",
                    text = secret,
                    desc = secret,
                    editable = true,
                    password = true,
                ),
                node(
                    className = "android.widget.EditText",
                    text = secret,
                    desc = "Account password",
                    editable = true,
                    password = true,
                ),
            ),
        )

        val jsonOutput = reader.readJson(
            listOf(
                RawScreenWindow(
                    packageName = "com.example.login",
                    isApplication = true,
                    isFocused = true,
                    isActive = true,
                    root = root,
                ),
            ),
        )

        assertFalse(jsonOutput.contains(secret))
        assertTrue(jsonOutput.contains(ScreenReader.REDACTED_PASSWORD))
        assertTrue(jsonOutput.contains("\"password\":true"))
        assertTrue(jsonOutput.contains("Account password"))
    }

    @Test
    fun rebuildsSequentialIdsOnEveryRead() {
        val reader = ScreenReader()
        val window = RawScreenWindow(
            packageName = "com.android.settings",
            isApplication = true,
            isFocused = true,
            isActive = true,
            root = node(
                className = "android.widget.FrameLayout",
                children = listOf(
                    node(text = "One", clickable = true),
                    node(text = "Two", clickable = true),
                ),
            ),
        )

        val first = reader.read(listOf(window))
        val second = reader.read(listOf(window))

        assertEquals(listOf(1, 2), first.nodes.map { it.id })
        assertEquals(listOf(1, 2), second.nodes.map { it.id })
    }

    @Test
    fun walksMultipleWindowsAndPrioritizesFocusedApplication() {
        val reader = ScreenReader()
        val systemWindow = RawScreenWindow(
            packageName = "com.android.systemui",
            isApplication = false,
            isFocused = false,
            isActive = false,
            root = node(text = "12:00", bounds = ScreenBounds(0, 0, 200, 80)),
        )
        val appWindow = RawScreenWindow(
            packageName = "com.android.vending",
            isApplication = true,
            isFocused = true,
            isActive = true,
            root = node(text = "Search apps", bounds = ScreenBounds(40, 120, 900, 240), clickable = true),
        )

        val dump = reader.read(listOf(systemWindow, appWindow))

        assertEquals("com.android.vending", dump.foregroundPackage)
        assertEquals(listOf("Search apps", "12:00"), dump.nodes.map { it.text })
    }

    @Test
    fun enforcesNodeAndJsonSizeCapsWithValidJson() {
        val children = (1..40).map { index ->
            node(
                text = "List item number $index with descriptive text for testing size limits",
                bounds = ScreenBounds(0, index * 50, 1080, index * 50 + 48),
                clickable = true,
            )
        }
        val window = RawScreenWindow(
            packageName = "com.android.settings",
            isApplication = true,
            isFocused = true,
            isActive = true,
            root = node(className = "android.widget.FrameLayout", children = children),
        )

        val nodeCappedReader = ScreenReader(maxNodes = 5, maxJsonChars = 10_000)
        val nodeCapped = nodeCappedReader.read(listOf(window))
        assertEquals(5, nodeCapped.nodes.size)
        assertEquals(true, nodeCapped.truncated)

        val charCap = 400
        val charCappedReader = ScreenReader(maxNodes = 100, maxJsonChars = charCap)
        val jsonText = charCappedReader.readJson(listOf(window))
        assertTrue("Expected <= $charCap chars, got ${jsonText.length}", jsonText.length <= charCap)
        val reparsed = Json.decodeFromString<ScreenDump>(jsonText)
        assertEquals(true, reparsed.truncated)
        assertTrue(reparsed.nodes.isNotEmpty())
        assertTrue(reparsed.nodes.size < 40)
    }
}
