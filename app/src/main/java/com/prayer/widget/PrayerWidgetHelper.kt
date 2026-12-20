package com.prayer.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import java.time.LocalDate

data class WidgetPalette(
    val theme: String,
    val isCream: Boolean,
    val isLight: Boolean,
    val colorGold: Int,
    val colorTextPrimary: Int,
    val colorTextSecondary: Int,
    val colorTextMuted: Int,
    val cardBg: Int,
    val pillBg: Int,
    val activeSlotBg: Int
)

object PrayerWidgetHelper {

    fun palette(context: Context): WidgetPalette {
        val sp = context.getSharedPreferences("prayer_cache", Context.MODE_PRIVATE)
        val theme = sp.getString("theme", "dark") ?: "dark"
        val isCream = theme == "cream"
        val isLight = theme == "light"
        return WidgetPalette(
            theme = theme,
            isCream = isCream,
            isLight = isLight,
            colorGold = when {
                isCream -> Color.parseColor("#8A6D33")
                isLight -> Color.parseColor("#9A7416")
                else -> Color.parseColor("#F5C030")
            },
            colorTextPrimary = when {
                isCream -> Color.parseColor("#342817")
                isLight -> Color.parseColor("#151B18")
                else -> Color.parseColor("#F4F7F5")
            },
            colorTextSecondary = when {
                isCream -> Color.parseColor("#6B593D")
                isLight -> Color.parseColor("#4E5D55")
                else -> Color.parseColor("#93AD9D")
            },
            colorTextMuted = when {
                isCream -> Color.parseColor("#9A8666")
                isLight -> Color.parseColor("#7F8F86")
                else -> Color.parseColor("#5B7566")
            },
            cardBg = when {
                isCream -> R.drawable.widget_bg_cream
                isLight -> R.drawable.widget_bg_light
                else -> R.drawable.widget_bg
            },
            pillBg = when {
                isCream -> R.drawable.widget_pill_bg_cream
                isLight -> R.drawable.widget_pill_bg_light
                else -> R.drawable.widget_pill_bg_dark
            },
            activeSlotBg = when {
                isCream -> R.drawable.widget_active_prayer_bg_cream
                isLight -> R.drawable.widget_active_prayer_bg_light
                else -> R.drawable.widget_active_prayer_bg
            }
        )
    }

    fun is24Hour(context: Context): Boolean {
        return context.getSharedPreferences("prayer_cache", Context.MODE_PRIVATE)
            .getBoolean("hour24", false)
    }

    fun elapsedPercent(context: Context, nextPrayer: NextPrayer, now: Long): Int {
        val schedule = nextPrayer.schedule
        val prayerIdx = PrayerConfig.PRAYERS.indexOf(nextPrayer.name)
        val prevAt = when {
            nextPrayer.name == "fajr" && (schedule["isha"] ?: 0L) < now ->
                schedule["isha"] ?: (now - 3600_000L)
            prayerIdx > 0 ->
                schedule[PrayerConfig.PRAYERS[prayerIdx - 1]] ?: (now - 3600_000L)
            else ->
                PrayerRepository.getDayTimes(context, LocalDate.now().minusDays(1)).times["isha"] ?: (now - 3600_000L)
        }
        val totalSpan = (nextPrayer.at - prevAt).coerceAtLeast(1L)
        val elapsed = (now - prevAt).coerceIn(0L, totalSpan)
        return ((elapsed * 100L) / totalSpan).toInt()
    }

    fun openAppPendingIntent(context: Context, code: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            code,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun refreshBroadcast(context: Context, receiverClass: Class<*>, action: String, code: Int): PendingIntent {
        val intent = Intent(context, receiverClass).setAction(action)
        return PendingIntent.getBroadcast(
            context,
            code,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun scheduleExactRefresh(context: Context, receiverClass: Class<*>, action: String, requestCode: Int, triggerAtMillis: Long) {
        try {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pi = refreshBroadcast(context, receiverClass, action, requestCode)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
            } else {
                am.setExact(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun refreshAllWidgets(context: Context) {
        context.sendBroadcast(Intent(context, PrayerWidget::class.java).setAction(PrayerWidget.ACTION_REFRESH))
        context.sendBroadcast(Intent(context, PrayerPillWidget::class.java).setAction(PrayerPillWidget.ACTION_REFRESH))
        context.sendBroadcast(Intent(context, PrayerQuoteWidget::class.java).setAction(PrayerQuoteWidget.ACTION_REFRESH))
    }
}
