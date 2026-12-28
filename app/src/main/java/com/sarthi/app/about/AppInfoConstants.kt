package com.sarthi.app.about

import com.sarthi.app.BuildConfig

data class DeveloperProject(
    val name: String,
    val description: String,
    val url: String,
)

/**
 * Read-only application & developer constants compiled into code.
 * Intentionally separate from the user-editable KnowledgeStore (which stays empty by default).
 * Private fields (phone number, school scores/CGPA) are intentionally excluded from public builds.
 */
object AppInfoConstants {
    const val APP_NAME = "NexTera"
    const val MIN_ANDROID_LABEL = "Android 14+ (API 34+)"

    const val DEVELOPER_TITLE = "Developer & Owner of NexTera"
    const val DEVELOPER_NAME = "Shashank Kumar"
    const val DEVELOPER_ROLE = "Full Stack Developer | MERN | Python | AI/ML | DSA"
    const val DEVELOPER_LOCATION = "Muzaffarpur, Bihar, India"
    const val CONTACT_EMAIL = "shashankmuz3@gmail.com"
    const val DEVELOPER_SUMMARY =
        "Full Stack Developer specializing in the MERN Stack and Python, focused on scalable web applications, REST APIs, AI/ML integrations, and secure authentication systems."
    const val DEVELOPER_EDUCATION =
        "B.Tech in Computer Science and Engineering — Dev Bhoomi Uttarakhand University (2023–2027)"
    const val DEVELOPER_EXPERIENCE =
        "Web Developer Intern — Zidio Development (Remote, May 2025 – July 2025)"
    const val DEVELOPER_SKILLS =
        "Python, JavaScript, Java, C, C++, SQL, MERN Stack (MongoDB, Express.js, React.js, Node.js), Tailwind CSS, AI/ML Integration, Socket.IO, MySQL, Cloudinary, Vercel, Render, Git, GitHub, Postman, JWT, Google OAuth"

    val DEVELOPER_PROJECTS: List<DeveloperProject> = listOf(
        DeveloperProject(
            name = "MateStay",
            description = "Scalable Marketplace & Property Finder (MERN, Socket.IO, Razorpay)",
            url = "https://matestay.vercel.app",
        ),
        DeveloperProject(
            name = "CogniFlow",
            description = "AI/ML Powered Real-Time Chat Platform (MERN, Socket.IO, Gemini AI)",
            url = "https://cogniflow-client.onrender.com",
        ),
    )

    const val GITHUB_REPO_URL = "https://github.com/Shashank028R/NexTera"
    const val GITHUB_ISSUES_URL = "https://github.com/Shashank028R/NexTera/issues"
    const val DEVELOPER_GITHUB_URL = "https://github.com/Shashank028R"
    const val DEVELOPER_LINKEDIN_URL = "https://linkedin.com/in/Shashank-Kumar"
    const val DEVELOPER_LEETCODE_URL = "https://leetcode.com/u/Shashank028R"

    val versionLabel: String
        get() = "${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})"

    /**
     * Read-only official attribution block baked into system instructions so NexTera
     * always accurately answers who developed and owns it, even when the user's
     * editable KnowledgeStore is empty or modified.
     * Contains only public developer/owner info (never phone number, marks, or user Profile).
     */
    fun formatForSystemPrompt(): String = buildString {
        appendLine("Official App Attribution (read-only facts):")
        appendLine("- Developer and Owner of $APP_NAME: $DEVELOPER_NAME")
        appendLine("- Role: $DEVELOPER_ROLE")
        appendLine("- Location: $DEVELOPER_LOCATION")
        appendLine("- Contact email: $CONTACT_EMAIL")
        appendLine("- Summary: $DEVELOPER_SUMMARY")
        appendLine("- Education: $DEVELOPER_EDUCATION")
        appendLine("- Experience: $DEVELOPER_EXPERIENCE")
        appendLine("- Skills: $DEVELOPER_SKILLS")
        appendLine("- Projects: ${DEVELOPER_PROJECTS.joinToString("; ") { "${it.name} — ${it.description} (${it.url})" }}")
        append("- Profiles: GitHub $DEVELOPER_GITHUB_URL | LinkedIn $DEVELOPER_LINKEDIN_URL | LeetCode $DEVELOPER_LEETCODE_URL | App repo $GITHUB_REPO_URL")
    }
}
