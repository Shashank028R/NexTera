package com.sarthi.app.research

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class ResearchCitation(
    val title: String,
    val uri: String,
)

@Serializable
data class ResearchFinding(
    val question: String,
    val summary: String,
    val sources: List<ResearchCitation> = emptyList(),
    val fallbackBrowserOnly: Boolean = false,
)

@Serializable
data class ResearchReport(
    val id: String,
    val topic: String,
    val subQuestions: List<String>,
    val findings: List<ResearchFinding>,
    val synthesis: String,
    val disagreements: String,
    val unknowns: String,
    val citations: List<ResearchCitation>,
    val requestsUsed: Int,
    val requestBudget: Int,
    val status: String, // "DONE", "CANCELLED", "PARTIAL_BROWSER", "ERROR"
    val createdAtMs: Long,
)

object ResearchBudget {
    /** 1 planning call + N grounded search calls + 1 synthesis call. */
    fun estimateMaxRequests(questionCount: Int): Int {
        val clamped = questionCount.coerceIn(1, 5)
        return 1 + clamped + 1
    }

    const val QUOTA_DISCLOSURE: String =
        "Gemini 3+ Google Search grounding includes 5,000 free search requests/month shared across models (then paid per query). If grounding is unavailable on your key, NexTera will tell you and offer Chrome browser-based reading."
}

object ResearchSafety {
    /**
     * Marks external web text strictly as untrusted data.
     * Phase 15 research is read-only and has NO access to phone action executors.
     */
    fun wrapUntrusted(sourceText: String): String {
        val cleaned = sourceText
            .replace(Regex("""[\u0000-\u0008\u000B\u000C\u000E-\u001F]"""), "")
            .trim()
        return "<untrusted_web_data>\n$cleaned\n</untrusted_web_data>"
    }

    fun isSafeWebUrl(uri: String): Boolean =
        uri.startsWith("https://") || uri.startsWith("http://")
}

object ResearchReportFormatter {
    fun toMarkdown(report: ResearchReport): String = buildString {
        append("# Research: ${report.topic}\n\n")
        append("- Status: **${report.status}**\n")
        append("- Requests used: **${report.requestsUsed} / ${report.requestBudget}**\n\n")

        if (report.subQuestions.isNotEmpty()) {
            append("## Planned Questions\n")
            report.subQuestions.forEachIndexed { idx, q ->
                append("${idx + 1}. $q\n")
            }
            append("\n")
        }

        append("## Findings\n")
        report.findings.forEach { finding ->
            append("### ${finding.question}\n")
            append("${finding.summary}\n")
            if (finding.sources.isNotEmpty()) {
                append("Sources: ")
                append(finding.sources.joinToString(", ") { "[${it.title}](${it.uri})" })
                append("\n")
            }
            if (finding.fallbackBrowserOnly) {
                append("*Note: Search grounding was unavailable; open in Chrome to inspect live sources.*\n")
            }
            append("\n")
        }

        if (report.synthesis.isNotBlank()) {
            append("## Summary\n${report.synthesis}\n\n")
        }
        if (report.disagreements.isNotBlank()) {
            append("## Disagreements & Conflicting Claims\n${report.disagreements}\n\n")
        }
        if (report.unknowns.isNotBlank()) {
            append("## Unknowns & Gaps\n${report.unknowns}\n\n")
        }
        if (report.citations.isNotEmpty()) {
            append("## Citations\n")
            report.citations.forEachIndexed { idx, c ->
                append("${idx + 1}. [${c.title}](${c.uri})\n")
            }
        }
    }.trimEnd()
}

class FileResearchStore(private val file: File) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Synchronized
    fun loadReports(): List<ResearchReport> {
        if (!file.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<ResearchReport>>(file.readText(Charsets.UTF_8))
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun saveReport(report: ResearchReport) {
        val updated = (listOf(report) + loadReports().filterNot { it.id == report.id }).take(MAX_REPORTS)
        write(updated)
    }

    @Synchronized
    fun deleteReport(id: String) {
        write(loadReports().filterNot { it.id == id })
    }

    private fun write(reports: List<ResearchReport>) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeText(json.encodeToString(reports), Charsets.UTF_8)
        if (!temp.renameTo(file)) {
            file.writeText(json.encodeToString(reports), Charsets.UTF_8)
            temp.delete()
        }
    }

    companion object {
        const val FILE_NAME = "nextera_research_reports.json"
        const val MAX_REPORTS = 20

        fun create(context: Context): FileResearchStore =
            FileResearchStore(File(context.filesDir, FILE_NAME))
    }
}
