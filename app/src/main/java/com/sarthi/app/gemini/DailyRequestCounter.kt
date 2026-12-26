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

object RequestCounter {
    private const val PREFS_NAME = "nextera_metrics"
    private const val KEY_DATE = "daily_request_date"
    private const val KEY_COUNT = "daily_request_count"

    @Volatile
    private var delegate: DailyRequestCounter? = null

    private val _todayCount = MutableStateFlow(0)
    val todayCount: StateFlow<Int> = _todayCount.asStateFlow()

    fun init(context: Context) {
        if (delegate != null) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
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
