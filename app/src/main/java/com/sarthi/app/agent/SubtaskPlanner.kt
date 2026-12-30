package com.sarthi.app.agent

import com.sarthi.app.gemini.GeminiPlannerClient
import com.sarthi.app.gemini.GeminiRestClient
import com.sarthi.app.gemini.GenerateStepResult
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

@Serializable
private data class PlannedSubtaskDto(
    val title: String = "",
    val successCheck: String = "",
)

@Serializable
private data class PlanDto(
    val subtasks: List<PlannedSubtaskDto> = emptyList(),
)

/**
 * Turns a high-level user goal into short subtasks, each with a verifiable success check.
 */
class SubtaskPlanner(
    private val geminiClient: GeminiPlannerClient,
    private val primaryModel: String = GeminiRestClient.DEFAULT_PLANNER_MODEL,
    private val fallbackModel: String = GeminiRestClient.FALLBACK_PLANNER_MODEL,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun plan(
        apiKey: String,
        goal: String,
        failureContext: String? = null,
    ): List<SubtaskItem> {
        val promptText = buildString {
            append("Goal: ${goal.trim()}\n")
            if (!failureContext.isNullOrBlank()) {
                append("Previous attempt issue: $failureContext\n")
                append("Create a simpler recovery plan.\n")
            }
            append("Return 1 to 6 short subtasks in JSON format using the submit_plan tool.")
        }

        val contents = buildJsonArray {
            add(
                buildJsonObject {
                    put("role", "user")
                    putJsonArray("parts") {
                        add(buildJsonObject { put("text", promptText) })
                    }
                },
            )
        }

        val (resolvedPrimary, resolvedFallback) = com.sarthi.app.providers.AutoModelRouter.resolveGeminiRestModels(
            primaryModel = primaryModel,
            fallbackModel = fallbackModel,
            preferFlashForTasks = false,
        )
        val tools = buildPlanToolJson()
        val first = geminiClient.generateNextStep(
            apiKey = apiKey,
            model = resolvedPrimary,
            systemInstruction = PLANNER_SYSTEM_PROMPT,
            contents = contents,
            tools = tools,
        )

        val result = if (first is GenerateStepResult.RateLimited ||
            (first is GenerateStepResult.Error && (first.isTimeout || first.isTransient))
        ) {
            geminiClient.generateNextStep(
                apiKey = apiKey,
                model = resolvedFallback,
                systemInstruction = PLANNER_SYSTEM_PROMPT,
                contents = contents,
                tools = tools,
            )
        } else {
            first
        }

        if (result is GenerateStepResult.Success) {
            val planCall = result.functionCalls.firstOrNull { it.name == "submit_plan" }
            if (planCall != null) {
                parseSubtasksFromArgs(planCall.args)?.takeIf { it.isNotEmpty() }?.let { return it }
            }
            if (!result.text.isNullOrBlank()) {
                parseSubtasksFromText(result.text)?.takeIf { it.isNotEmpty() }?.let { return it }
            }
        }

        // Safe fallback: single subtask wrapping the user's goal directly.
        return listOf(
            SubtaskItem(
                id = 1,
                title = goal.trim(),
                successCheck = "Verify on screen that the goal is achieved.",
            ),
        )
    }

    internal fun parseSubtasksFromArgs(args: JsonObject): List<SubtaskItem>? = runCatching {
        val dto = json.decodeFromString<PlanDto>(args.toString())
        normalize(dto.subtasks)
    }.getOrNull()

    internal fun parseSubtasksFromText(text: String): List<SubtaskItem>? = runCatching {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val dto = json.decodeFromString<PlanDto>(text.substring(start, end + 1))
        normalize(dto.subtasks)
    }.getOrNull()

    private fun normalize(items: List<PlannedSubtaskDto>): List<SubtaskItem> {
        return items
            .mapNotNull { dto ->
                val title = dto.title.trim()
                if (title.isEmpty()) return@mapNotNull null
                val check = dto.successCheck.trim().ifEmpty { "Verify on screen that \"$title\" succeeded." }
                title to check
            }
            .take(6)
            .mapIndexed { index, (title, check) ->
                SubtaskItem(
                    id = index + 1,
                    title = title,
                    successCheck = check,
                )
            }
    }

    private fun buildPlanToolJson(): JsonArray = buildJsonArray {
        add(
            buildJsonObject {
                putJsonArray("functionDeclarations") {
                    add(
                        buildJsonObject {
                            put("name", "submit_plan")
                            put("description", "Submit an ordered list of short Android subtasks with verifiable success checks.")
                            putJsonObject("parameters") {
                                put("type", "OBJECT")
                                putJsonObject("properties") {
                                    putJsonObject("subtasks") {
                                        put("type", "ARRAY")
                                        putJsonObject("items") {
                                            put("type", "OBJECT")
                                            putJsonObject("properties") {
                                                putJsonObject("title") {
                                                    put("type", "STRING")
                                                    put("description", "Short action step.")
                                                }
                                                putJsonObject("successCheck") {
                                                    put("type", "STRING")
                                                    put("description", "What must be visible on screen to confirm this subtask succeeded.")
                                                }
                                            }
                                            putJsonArray("required") {
                                                add(JsonPrimitive("title"))
                                                add(JsonPrimitive("successCheck"))
                                            }
                                        }
                                    }
                                }
                                putJsonArray("required") { add(JsonPrimitive("subtasks")) }
                            }
                        },
                    )
                }
            },
        )
    }

    companion object {
        private val PLANNER_SYSTEM_PROMPT = """
            You are a concise Android task planner.
            Break the user's goal into 1 to 6 short, concrete subtasks.
            Each subtask must have a clear, observable successCheck based on screen state.
            For multi-app file + prompt tasks (e.g., find a file, attach it in another app, write a prompt, and send it):
            1. Search files with find_files (metadata only); call ask_user ONLY if several match.
            2. Share/attach via share_file_to_app (preferred direct path) or the app's UI picker (SafetyGate automatically asks approval ONCE).
            3. Wait for upload/attachment chip to appear on screen.
            4. Type the prompt (if not already prefilled) and verify both file and prompt are visible.
            5. Tap Send (SafetyGate automatically asks final approval ONCE), then verify it was actually sent on screen.
            Do NOT add extra ask_user confirmation steps before share_file_to_app or Send.
            "Opened <app>" is NEVER completion.
            Always respond by calling submit_plan.
        """.trimIndent()
    }
}
