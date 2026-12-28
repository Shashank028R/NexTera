package com.sarthi.app.gemini

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalDate

interface DailyCounterStorage {
    fun getDate(): String?
    fun getCount(): Int
    fun save(date: String, count: Int)
}

/**
 * Pure-Kotlin daily request counter that resets automatically when the local date changes.
 */
class DailyRequestCounter(
    private val storage: DailyCounterStorage,
    private val todayProvider: () -> String = { LocalDate.now().toString() },
) {
    private val _todayCount = MutableStateFlow(currentCount())
    val todayCount: StateFlow<Int> = _todayCount.asStateFlow()

    @Synchronized
    fun currentCount(): Int {
        val today = todayProvider()
        val storedDate = storage.getDate()
        return if (storedDate == today) storage.getCount().coerceAtLeast(0) else 0
    }

    @Synchronized
    fun increment(): Int {
        val today = todayProvider()
        val next = if (storage.getDate() == today) storage.getCount().coerceAtLeast(0) + 1 else 1
        storage.save(today, next)
        _todayCount.value = next
        return next
    }

    @Synchronized
    fun reset() {
        val today = todayProvider()
        storage.save(today, 0)
        _todayCount.value = 0
    }
}

enum class QuotaLevel {
    NORMAL,
    WARNING,
    CRITICAL,
}

object QuotaMeterHelper {
    const val DEFAULT_DAILY_BUDGET = 250

    fun fraction(used: Int, budget: Int): Float {
        if (budget <= 0) return 0f
        return (used.toFloat() / budget.toFloat()).coerceIn(0f, 1f)
    }

    fun level(used: Int, budget: Int): QuotaLevel {
        val f = fraction(used, budget)
        return when {
            f >= 0.95f -> QuotaLevel.CRITICAL
            f >= 0.75f -> QuotaLevel.WARNING
            else -> QuotaLevel.NORMAL
        }
    }
}

enum class QuotaCategory {
    TEXT,
    ACTION,
    IMAGE,
    AUDIO,
}

data class CategoryQuotaSnapshot(
    val usedToday: Int = 0,
    val lastHttpCode: Int? = null,
    val lastError: String? = null,
    val lastUpdatedMs: Long = 0L,
) {
    val isHealthy: Boolean get() = lastHttpCode == null || lastHttpCode in 200..299
    val statusLabel: String
        get() = when {
            lastHttpCode == 429 -> "429 Limit"
            lastHttpCode == 401 || lastHttpCode == 403 -> "$lastHttpCode Auth"
            lastHttpCode != null && lastHttpCode >= 400 -> "Err $lastHttpCode"
            usedToday > 0 -> "OK"
            else -> "Ready"
        }
}

data class QuotaDashboardState(
    val totalUsed: Int = 0,
    val totalBudget: Int = QuotaMeterHelper.DEFAULT_DAILY_BUDGET,
    val text: CategoryQuotaSnapshot = CategoryQuotaSnapshot(),
    val action: CategoryQuotaSnapshot = CategoryQuotaSnapshot(),
    val image: CategoryQuotaSnapshot = CategoryQuotaSnapshot(),
    val audio: CategoryQuotaSnapshot = CategoryQuotaSnapshot(),
) {
    val latestError: String?
        get() = listOf(audio, image, action, text)
            .filter { !it.isHealthy && !it.lastError.isNullOrBlank() }
            .maxByOrNull { it.lastUpdatedMs }
            ?.lastError
}

object RequestCounter {
    private const val PREFS_NAME = "nextera_metrics"
    private const val KEY_DATE = "daily_request_date"
    private const val KEY_COUNT = "daily_request_count"
    private const val KEY_BUDGET = "daily_request_budget"
    private const val KEY_TEXT_COUNT = "daily_text_count"
    private const val KEY_ACTION_COUNT = "daily_action_count"
    private const val KEY_IMAGE_COUNT = "daily_image_count"
    private const val KEY_AUDIO_COUNT = "daily_audio_count"

    @Volatile
    private var delegate: DailyRequestCounter? = null

    @Volatile
    private var appPrefs: android.content.SharedPreferences? = null

    private val _todayCount = MutableStateFlow(0)
    val todayCount: StateFlow<Int> = _todayCount.asStateFlow()

    private val _dailyBudget = MutableStateFlow(QuotaMeterHelper.DEFAULT_DAILY_BUDGET)
    val dailyBudget: StateFlow<Int> = _dailyBudget.asStateFlow()

    private val _dashboard = MutableStateFlow(QuotaDashboardState())
    val dashboard: StateFlow<QuotaDashboardState> = _dashboard.asStateFlow()

    fun init(context: Context) {
        if (delegate != null) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        appPrefs = prefs
        val storage = object : DailyCounterStorage {
            override fun getDate(): String? = prefs.getString(KEY_DATE, null)
            override fun getCount(): Int = prefs.getInt(KEY_COUNT, 0)
            override fun save(date: String, count: Int) {
                prefs.edit().putString(KEY_DATE, date).putInt(KEY_COUNT, count).apply()
            }
        }
        val counter = DailyRequestCounter(storage)
        delegate = counter
        val total = counter.currentCount()
        val budget = prefs.getInt(KEY_BUDGET, QuotaMeterHelper.DEFAULT_DAILY_BUDGET).coerceAtLeast(10)
        _todayCount.value = total
        _dailyBudget.value = budget
        val isToday = prefs.getString(KEY_DATE, null) == LocalDate.now().toString()
        _dashboard.value = QuotaDashboardState(
            totalUsed = total,
            totalBudget = budget,
            text = CategoryQuotaSnapshot(usedToday = if (isToday) prefs.getInt(KEY_TEXT_COUNT, 0) else 0),
            action = CategoryQuotaSnapshot(usedToday = if (isToday) prefs.getInt(KEY_ACTION_COUNT, 0) else 0),
            image = CategoryQuotaSnapshot(usedToday = if (isToday) prefs.getInt(KEY_IMAGE_COUNT, 0) else 0),
            audio = CategoryQuotaSnapshot(usedToday = if (isToday) prefs.getInt(KEY_AUDIO_COUNT, 0) else 0),
        )
    }

    fun setDailyBudget(budget: Int) {
        val clamped = budget.coerceIn(10, 5_000)
        appPrefs?.edit()?.putInt(KEY_BUDGET, clamped)?.apply()
        _dailyBudget.value = clamped
        _dashboard.value = _dashboard.value.copy(totalBudget = clamped)
    }

    fun recordRequest(category: QuotaCategory = QuotaCategory.TEXT) {
        val counter = delegate ?: return
        val today = LocalDate.now().toString()
        val prefs = appPrefs
        val prevDate = prefs?.getString(KEY_DATE, null)
        val total = counter.increment()
        val textN = if (prevDate == today) prefs?.getInt(KEY_TEXT_COUNT, 0) ?: 0 else 0
        val actionN = if (prevDate == today) prefs?.getInt(KEY_ACTION_COUNT, 0) ?: 0 else 0
        val imageN = if (prevDate == today) prefs?.getInt(KEY_IMAGE_COUNT, 0) ?: 0 else 0
        val audioN = if (prevDate == today) prefs?.getInt(KEY_AUDIO_COUNT, 0) ?: 0 else 0
        val nextText = if (category == QuotaCategory.TEXT) textN + 1 else textN
        val nextAction = if (category == QuotaCategory.ACTION) actionN + 1 else actionN
        val nextImage = if (category == QuotaCategory.IMAGE) imageN + 1 else imageN
        val nextAudio = if (category == QuotaCategory.AUDIO) audioN + 1 else audioN
        prefs?.edit()
            ?.putInt(KEY_TEXT_COUNT, nextText)
            ?.putInt(KEY_ACTION_COUNT, nextAction)
            ?.putInt(KEY_IMAGE_COUNT, nextImage)
            ?.putInt(KEY_AUDIO_COUNT, nextAudio)
            ?.apply()
        _todayCount.value = total
        val cur = _dashboard.value
        _dashboard.value = cur.copy(
            totalUsed = total,
            text = cur.text.copy(usedToday = nextText),
            action = cur.action.copy(usedToday = nextAction),
            image = cur.image.copy(usedToday = nextImage),
            audio = cur.audio.copy(usedToday = nextAudio),
        )
    }

    fun recordCategoryStatus(
        category: QuotaCategory,
        httpCode: Int,
        errorDetail: String? = null,
    ) {
        val cur = _dashboard.value
        val snapUpdate: (CategoryQuotaSnapshot) -> CategoryQuotaSnapshot = { old ->
            old.copy(
                lastHttpCode = httpCode,
                lastError = if (httpCode in 200..299) null else errorDetail?.take(140),
                lastUpdatedMs = System.currentTimeMillis(),
            )
        }
        _dashboard.value = when (category) {
            QuotaCategory.TEXT -> cur.copy(text = snapUpdate(cur.text))
            QuotaCategory.ACTION -> cur.copy(action = snapUpdate(cur.action))
            QuotaCategory.IMAGE -> cur.copy(image = snapUpdate(cur.image))
            QuotaCategory.AUDIO -> cur.copy(audio = snapUpdate(cur.audio))
        }
    }

    fun refresh() {
        val counter = delegate ?: return
        val total = counter.currentCount()
        _todayCount.value = total
        _dashboard.value = _dashboard.value.copy(totalUsed = total)
    }

    const val AI_STUDIO_RATE_LIMITS_URL = "https://aistudio.google.com/rate-limit?timeRange=last-28-days"
}
