package com.sarthi.app.gemini

import com.sarthi.app.safety.AgentAction
import com.sarthi.app.safety.ScrollDirection
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

object ToolDeclarations {

    val allToolNames: Set<String> = setOf(
        "read_screen",
        "read_notifications",
        "screenshot",
        "highlight",
        "tap",
        "long_press",
        "type_text",
        "press_enter",
        "scroll",
        "swipe",
        "back",
        "home",
        "recents",
        "notifications",
        "open_app",
        "open_settings",
        "web_search",
        "call_contact",
        "find_files",
        "share_file_to_app",
        "wait",
        "ask_user",
        "done",
    )

    /**
     * Gemini REST `tools` payload containing every tool in architecture.md except screenshot.
     */
    fun buildToolsJson(): JsonArray = buildJsonArray {
        add(
            buildJsonObject {
                putJsonArray("functionDeclarations") {
                    add(noArgTool("read_screen", "Read the current visible screen as compact JSON with node ids, labels, bounds, and flags."))
                    add(
                        noArgTool(
                            "read_notifications",
                            "Read active phone notifications as sanitized JSON (app, title, text). Protected banking/UPI/password notifications and OTP/PIN codes are automatically hidden.",
                        ),
                    )
                    add(
                        noArgTool(
                            "screenshot",
                            "Capture a downscaled JPEG screenshot ONLY when the node tree is insufficient (e.g., images, charts, unlabeled icons) or the user asks what is on screen. Blocked in banking/UPI/password apps.",
                        ),
                    )
                    add(
                        tool(
                            name = "highlight",
                            description = "Circle/highlight a UI element on screen WITHOUT tapping it (use when user asks 'show me where').",
                            properties = mapOf(
                                "id" to intProp("Element id from the latest screen JSON."),
                                "label" to stringProp("Optional short label shown beside the highlight."),
                            ),
                            required = listOf("id"),
                        ),
                    )
                    add(
                        tool(
                            name = "tap",
                            description = "Tap a UI element by its node id from the latest read_screen result.",
                            properties = mapOf("id" to intProp("Element id from the latest screen JSON.")),
                            required = listOf("id"),
                        ),
                    )
                    add(
                        tool(
                            name = "long_press",
                            description = "Long-press a UI element by its node id.",
                            properties = mapOf("id" to intProp("Element id from the latest screen JSON.")),
                            required = listOf("id"),
                        ),
                    )
                    add(
                        tool(
                            name = "type_text",
                            description = "Type text into an editable field by its node id. Pass an empty string \"\" to clear all text from the field. Never used for password/OTP/PIN fields.",
                            properties = mapOf(
                                "id" to intProp("Editable element id from the latest screen JSON."),
                                "text" to stringProp("Text to enter, or empty string \"\" to clear the field."),
                            ),
                            required = listOf("id", "text"),
                        ),
                    )
                    add(noArgTool("press_enter", "Press the IME Enter / Search / Send action on the focused input field."))
                    add(
                        tool(
                            name = "scroll",
                            description = "Scroll a scrollable container by node id.",
                            properties = mapOf(
                                "id" to intProp("Scrollable container id from the latest screen JSON."),
                                "dir" to buildJsonObject {
                                    put("type", "STRING")
                                    put("description", "Scroll direction.")
                                    putJsonArray("enum") {
                                        add(JsonPrimitive("up"))
                                        add(JsonPrimitive("down"))
                                        add(JsonPrimitive("left"))
                                        add(JsonPrimitive("right"))
                                    }
                                },
                            ),
                            required = listOf("id", "dir"),
                        ),
                    )
                    add(
                        tool(
                            name = "swipe",
                            description = "Swipe from (x1, y1) to (x2, y2) in screen pixels.",
                            properties = mapOf(
                                "x1" to intProp("Start X coordinate."),
                                "y1" to intProp("Start Y coordinate."),
                                "x2" to intProp("End X coordinate."),
                                "y2" to intProp("End Y coordinate."),
                            ),
                            required = listOf("x1", "y1", "x2", "y2"),
                        ),
                    )
                    add(noArgTool("back", "Navigate back (global Back button)."))
                    add(noArgTool("home", "Go to the home screen."))
                    add(noArgTool("recents", "Open recent apps."))
                    add(noArgTool("notifications", "Pull down the notification shade."))
                    add(
                        tool(
                            name = "open_app",
                            description = "Open an installed app by its launcher display name (e.g., \"YouTube\", \"Play Store\", \"Settings\").",
                            properties = mapOf("name" to stringProp("App display name.")),
                            required = listOf("name"),
                        ),
                    )
                    add(
                        tool(
                            name = "open_settings",
                            description = "Open a specific Android Settings page (e.g., home, wifi, bluetooth, display, sound, battery, apps, security, privacy, accessibility, notifications, storage, location, network, date, language).",
                            properties = mapOf("page" to stringProp("Settings page name.")),
                            required = listOf("page"),
                        ),
                    )
                    add(
                        tool(
                            name = "web_search",
                            description = "Open Google search results directly in Chrome (or default browser) in one instant step. Use whenever the user wants to search the web or look up results online.",
                            properties = mapOf("query" to stringProp("Search query text.")),
                            required = listOf("query"),
                        ),
                    )
                    add(
                        tool(
                            name = "call_contact",
                            description = "Look up a contact by name or phone number and place a call (always triggers a SafetyGate Allow/Deny confirmation card first). Set speakerphone=true when the user asks to call on speaker.",
                            properties = mapOf(
                                "target" to stringProp("Contact display name or phone number."),
                                "speakerphone" to buildJsonObject {
                                    put("type", "BOOLEAN")
                                    put("description", "Set true if the user asked to place the call on speakerphone.")
                                },
                            ),
                            required = listOf("target"),
                        ),
                    )
                    add(
                        tool(
                            name = "find_files",
                            description = "Search local phone files (PDF/DOCX/TXT/images) by metadata ONLY (no bytes read). Returns matching file ids, names, types, and sizes.",
                            properties = mapOf(
                                "query" to stringProp("Filename keyword (e.g., resume, invoice, dummy)."),
                                "file_type" to stringProp("Optional filter: pdf, docx, txt, image."),
                            ),
                            required = listOf("query"),
                        ),
                    )
                    add(
                        tool(
                            name = "share_file_to_app",
                            description = "Share a found local file directly into ANY installed app via Android ACTION_SEND intent (works for ChatGPT, Claude, Gmail, Drive, WhatsApp, etc.). Requires explicit user approval showing file name, size, and target app. Use when attaching via UI picker fails or as a faster direct path, then continue verifying upload, typing the prompt, confirming before Send, and verifying sent.",
                            properties = mapOf(
                                "file_id" to stringProp("Exact file id returned by find_files."),
                                "file_name" to stringProp("Exact file display name returned by find_files."),
                                "app_name" to stringProp("Target installed app display name (e.g., ChatGPT, Gmail, Claude)."),
                                "text" to stringProp("Optional prompt/caption text to prefill alongside the file."),
                            ),
                            required = listOf("file_name", "app_name"),
                        ),
                    )
                    add(
                        tool(
                            name = "wait",
                            description = "Wait briefly for an app or screen transition to settle (max 10000 ms).",
                            properties = mapOf("ms" to intProp("Milliseconds to wait (0..10000).")),
                            required = listOf("ms"),
                        ),
                    )
                    add(
                        tool(
                            name = "ask_user",
                            description = "Ask the user a clarifying question when the request is ambiguous or requires their choice.",
                            properties = mapOf("question" to stringProp("Short clear question for the user.")),
                            required = listOf("question"),
                        ),
                    )
                    add(
                        tool(
                            name = "done",
                            description = "Finish the task after verifying the result on screen.",
                            properties = mapOf("summary" to stringProp("Brief summary of the verified outcome.")),
                            required = listOf("summary"),
                        ),
                    )
                }
            },
        )
    }

    fun parseAction(name: String, args: JsonObject): AgentAction? = when (name) {
        "read_screen" -> AgentAction.ReadScreen
        "read_notifications" -> AgentAction.ReadNotifications
        "screenshot" -> AgentAction.Screenshot
        "highlight" -> {
            val id = args.intArg("id")?.takeIf { it > 0 } ?: return null
            val label = args.stringArg("label")?.trim()?.takeIf { it.isNotEmpty() }
            AgentAction.Highlight(id, label)
        }
        "tap" -> args.intArg("id")?.takeIf { it > 0 }?.let { AgentAction.Tap(it) }
        "long_press" -> args.intArg("id")?.takeIf { it > 0 }?.let { AgentAction.LongPress(it) }
        "type_text" -> {
            val id = args.intArg("id")?.takeIf { it > 0 } ?: return null
            val text = args.stringArg("text") ?: return null
            AgentAction.TypeText(id, text)
        }

        "press_enter" -> AgentAction.PressEnter
        "scroll" -> {
            val id = args.intArg("id")?.takeIf { it > 0 } ?: return null
            val dir = args.stringArg("dir")?.let(ScrollDirection::parse) ?: return null
            AgentAction.Scroll(id, dir)
        }

        "swipe" -> {
            val x1 = args.intArg("x1") ?: return null
            val y1 = args.intArg("y1") ?: return null
            val x2 = args.intArg("x2") ?: return null
            val y2 = args.intArg("y2") ?: return null
            AgentAction.Swipe(x1, y1, x2, y2)
        }

        "back" -> AgentAction.Back
        "home" -> AgentAction.Home
        "recents" -> AgentAction.Recents
        "notifications" -> AgentAction.Notifications
        "open_app" -> args.stringArg("name")?.trim()?.takeIf { it.isNotEmpty() }?.let { AgentAction.OpenApp(it) }
        "open_settings" -> args.stringArg("page")?.trim()?.takeIf { it.isNotEmpty() }?.let { AgentAction.OpenSettings(it) }
        "web_search" -> args.stringArg("query")?.trim()?.takeIf { it.isNotEmpty() }?.let { AgentAction.WebSearch(it) }
        "call_contact" -> args.stringArg("target")?.trim()?.takeIf { it.isNotEmpty() }?.let {
            AgentAction.CallContact(it, speakerphone = args["speakerphone"]?.jsonPrimitive?.booleanOrNull == true)
        }
        "find_files" -> args.stringArg("query")?.trim()?.takeIf { it.isNotEmpty() }?.let {
            AgentAction.FindFiles(it, fileType = args.stringArg("file_type")?.trim()?.takeIf { t -> t.isNotEmpty() })
        }
        "share_file_to_app" -> {
            val fileName = args.stringArg("file_name")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val appName = args.stringArg("app_name")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            AgentAction.ShareFileToApp(
                fileName = fileName,
                appName = appName,
                fileId = args.stringArg("file_id")?.trim()?.takeIf { it.isNotEmpty() },
                text = args.stringArg("text")?.trim()?.takeIf { it.isNotEmpty() },
            )
        }
        "wait" -> AgentAction.Wait((args.longArg("ms") ?: 1000L).coerceIn(0L, 10_000L))
        "ask_user" -> args.stringArg("question")?.trim()?.takeIf { it.isNotEmpty() }?.let { AgentAction.AskUser(it) }
        "done" -> args.stringArg("summary")?.trim()?.takeIf { it.isNotEmpty() }?.let { AgentAction.Done(it) }
        else -> null
    }

    private fun noArgTool(name: String, description: String): JsonObject = buildJsonObject {
        put("name", name)
        put("description", description)
        putJsonObject("parameters") {
            put("type", "OBJECT")
            putJsonObject("properties") {}
        }
    }

    private fun tool(
        name: String,
        description: String,
        properties: Map<String, JsonElement>,
        required: List<String>,
    ): JsonObject = buildJsonObject {
        put("name", name)
        put("description", description)
        putJsonObject("parameters") {
            put("type", "OBJECT")
            putJsonObject("properties") {
                properties.forEach { (key, value) -> put(key, value) }
            }
            putJsonArray("required") {
                required.forEach { add(JsonPrimitive(it)) }
            }
        }
    }

    private fun intProp(description: String): JsonObject = buildJsonObject {
        put("type", "INTEGER")
        put("description", description)
    }

    private fun stringProp(description: String): JsonObject = buildJsonObject {
        put("type", "STRING")
        put("description", description)
    }

    private fun JsonObject.intArg(key: String): Int? = this[key]?.jsonPrimitive?.intOrNull
    private fun JsonObject.longArg(key: String): Long? = this[key]?.jsonPrimitive?.longOrNull
    private fun JsonObject.stringArg(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull
}
