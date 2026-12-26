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

object RequestCounter {
    private const val PREFS_NAME = "nextera_metrics"
    private const val KEY_DATE = "daily_request_date"
    private const val KEY_COUNT = "daily_request_count"
    private const val KEY_BUDGET = "daily_request_budget"

    @Volatile
    private var delegate: DailyRequestCounter? = null

    @Volatile
    private var appPrefs: android.content.SharedPreferences? = null

    private val _todayCount = MutableStateFlow(0)
    val todayCount: StateFlow<Int> = _todayCount.asStateFlow()

    private val _dailyBudget = MutableStateFlow(QuotaMeterHelper.DEFAULT_DAILY_BUDGET)
    val dailyBudget: StateFlow<Int> = _dailyBudget.asStateFlow()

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
        _todayCount.value = counter.currentCount()
        _dailyBudget.value = prefs.getInt(KEY_BUDGET, QuotaMeterHelper.DEFAULT_DAILY_BUDGET).coerceAtLeast(10)
    }

    fun setDailyBudget(budget: Int) {
        val clamped = budget.coerceIn(10, 5_000)
        appPrefs?.edit()?.putInt(KEY_BUDGET, clamped)?.apply()
        _dailyBudget.value = clamped
    }

    fun recordRequest() {
        val counter = delegate ?: return
        _todayCount.value = counter.increment()
    }

    fun refresh() {
        val counter = delegate ?: return
        _todayCount.value = counter.currentCount()
    }
}
