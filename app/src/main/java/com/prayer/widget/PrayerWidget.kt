package com.prayer.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class PrayerWidget : AppWidgetProvider() {

    companion object {
        const val ACTION_REFRESH = "com.prayer.widget.ACTION_REFRESH"
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            AppWidgetManager.ACTION_APPWIDGET_UPDATE,
            ACTION_REFRESH,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_DATE_CHANGED,
            AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED -> {
                val pendingResult = goAsync()
                val appContext = context.applicationContext
                Thread {
                    try {
                        refresh(appContext)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    } finally {
                        pendingResult.finish()
                    }
                }.start()
            }
            else -> super.onReceive(context, intent)
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        Thread {
            try {
                refresh(appContext)
            } finally {
                pendingResult.finish()
            }
        }.start()
    }

    private fun refresh(context: Context) {
        val mgr = AppWidgetManager.getInstance(context)
        val ids = mgr.getAppWidgetIds(ComponentName(context, PrayerWidget::class.java))
        if (ids.isEmpty()) return

        val p = PrayerWidgetHelper.palette(context)
        val use24 = PrayerWidgetHelper.is24Hour(context)
        val views = RemoteViews(context.packageName, R.layout.widget)

        views.setOnClickPendingIntent(R.id.widget_root, PrayerWidgetHelper.openAppPendingIntent(context, 100))
        views.setOnClickPendingIntent(
            R.id.btn_refresh,
            PrayerWidgetHelper.refreshBroadcast(context, PrayerWidget::class.java, ACTION_REFRESH, 101)
        )

        views.setInt(R.id.widget_root, "setBackgroundResource", p.cardBg)
        views.setTextColor(R.id.widget_title, p.colorTextSecondary)
        views.setTextColor(R.id.btn_refresh, p.colorGold)
        views.setTextColor(R.id.label, p.colorTextSecondary)
        views.setTextColor(R.id.count, p.colorGold)

        // Toggle theme-matched progress bar
        views.setViewVisibility(R.id.widget_progress_dark, if (!p.isCream && !p.isLight) View.VISIBLE else View.GONE)
        views.setViewVisibility(R.id.widget_progress_cream, if (p.isCream) View.VISIBLE else View.GONE)
        views.setViewVisibility(R.id.widget_progress_light, if (p.isLight) View.VISIBLE else View.GONE)

        try {
            val now = System.currentTimeMillis()
            val nextInfo = PrayerRepository.getNextPrayer(context, now)
            val schedule = nextInfo.schedule
            val nextName = nextInfo.name
            val nextAt = nextInfo.at

            val zone = ZoneId.systemDefault()
            val fmt = DateTimeFormatter.ofPattern(if (use24) "HH:mm" else "h:mm")

            val city = PrayerRepository.getCityName(context).split(",")[0].trim()
            views.setTextViewText(R.id.widget_title, "Prayer Times · $city")

            PrayerSyncJobService.scheduleDailySync(context)
            if (!PrayerRepository.isNetworkAvailable(context) && !PrayerRepository.isSyncedForDate(context, LocalDate.now())) {
                PrayerSyncJobService.scheduleImmediateOnlineSync(context)
            }

            val enName = PrayerConfig.EN_NAMES[nextName] ?: nextName
            val arName = PrayerConfig.AR_NAMES[nextName] ?: ""
            views.setTextViewText(R.id.label, "NEXT: ${enName.uppercase()} · $arName")

            views.setViewVisibility(R.id.count, View.VISIBLE)
            views.setChronometerCountDown(R.id.count, true)
            views.setChronometer(R.id.count, SystemClock.elapsedRealtime() + (nextAt - now), null, true)

            val pct = PrayerWidgetHelper.elapsedPercent(context, nextInfo, now)
            val activeProgressId = when {
                p.isCream -> R.id.widget_progress_cream
                p.isLight -> R.id.widget_progress_light
                else -> R.id.widget_progress_dark
            }
            views.setProgressBar(activeProgressId, 100, pct, false)

            val rowViews = mapOf(
                "fajr" to R.id.p_fajr,
                "dhuhr" to R.id.p_dhuhr,
                "asr" to R.id.p_asr,
                "maghrib" to R.id.p_maghrib,
                "isha" to R.id.p_isha
            )
            for ((key, viewId) in rowViews) {
                val ms = schedule[key]
                val tStr = if (ms != null) Instant.ofEpochMilli(ms).atZone(zone).format(fmt) else "--:--"
                val label = PrayerConfig.EN_NAMES[key] ?: key
                views.setTextViewText(viewId, "$label\n$tStr")

                if (key == nextName) {
                    views.setTextColor(viewId, p.colorGold)
                    views.setInt(viewId, "setBackgroundResource", p.activeSlotBg)
                } else if (ms != null && ms < now) {
                    views.setTextColor(viewId, p.colorTextMuted)
                    views.setInt(viewId, "setBackgroundResource", 0)
                } else {
                    views.setTextColor(viewId, p.colorTextPrimary)
                    views.setInt(viewId, "setBackgroundResource", 0)
                }
            }

            PrayerWidgetHelper.scheduleExactRefresh(context, PrayerWidget::class.java, ACTION_REFRESH, 200, nextAt + 1200L)
        } catch (e: Exception) {
            e.printStackTrace()
            views.setTextViewText(R.id.label, "Prayer Times · Tap to refresh")
            views.setViewVisibility(R.id.count, View.GONE)
            PrayerWidgetHelper.scheduleExactRefresh(context, PrayerWidget::class.java, ACTION_REFRESH, 200, System.currentTimeMillis() + 15 * 60_000L)
        }

        mgr.updateAppWidget(ids, views)
        PrayerLiveTickerService.updateAodNotification(context)
    }
}
