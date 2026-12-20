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
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class PrayerPillWidget : AppWidgetProvider() {

    companion object {
        const val ACTION_REFRESH = "com.prayer.widget.ACTION_PILL_REFRESH"
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            AppWidgetManager.ACTION_APPWIDGET_UPDATE,
            ACTION_REFRESH,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_DATE_CHANGED -> {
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
        val ids = mgr.getAppWidgetIds(ComponentName(context, PrayerPillWidget::class.java))
        if (ids.isEmpty()) return

        val p = PrayerWidgetHelper.palette(context)
        val use24 = PrayerWidgetHelper.is24Hour(context)
        val views = RemoteViews(context.packageName, R.layout.widget_pill)

        views.setOnClickPendingIntent(R.id.pill_root, PrayerWidgetHelper.openAppPendingIntent(context, 300))
        views.setInt(R.id.pill_root, "setBackgroundResource", p.pillBg)
        views.setInt(R.id.pill_icon, "setColorFilter", p.colorGold)
        views.setTextColor(R.id.pill_name, p.colorTextPrimary)
        views.setTextColor(R.id.pill_sub, p.colorTextSecondary)
        views.setTextColor(R.id.pill_count, p.colorGold)

        views.setViewVisibility(R.id.pill_progress_dark, if (!p.isCream && !p.isLight) View.VISIBLE else View.GONE)
        views.setViewVisibility(R.id.pill_progress_cream, if (p.isCream) View.VISIBLE else View.GONE)
        views.setViewVisibility(R.id.pill_progress_light, if (p.isLight) View.VISIBLE else View.GONE)

        try {
            val now = System.currentTimeMillis()
            val nextInfo = PrayerRepository.getNextPrayer(context, now)
            val enName = PrayerConfig.EN_NAMES[nextInfo.name] ?: nextInfo.name
            val arName = PrayerConfig.AR_NAMES[nextInfo.name] ?: ""
            val city = PrayerRepository.getCityName(context).split(",")[0].trim()
            val fmt = DateTimeFormatter.ofPattern(if (use24) "HH:mm" else "h:mm a")
            val timeStr = Instant.ofEpochMilli(nextInfo.at).atZone(ZoneId.systemDefault()).format(fmt)

            views.setTextViewText(R.id.pill_name, "$enName · $arName")
            views.setTextViewText(R.id.pill_sub, "$city · at $timeStr")
            views.setChronometerCountDown(R.id.pill_count, true)
            views.setChronometer(R.id.pill_count, SystemClock.elapsedRealtime() + (nextInfo.at - now), null, true)

            val pct = PrayerWidgetHelper.elapsedPercent(context, nextInfo, now)
            val progressId = when {
                p.isCream -> R.id.pill_progress_cream
                p.isLight -> R.id.pill_progress_light
                else -> R.id.pill_progress_dark
            }
            views.setProgressBar(progressId, 100, pct, false)

            PrayerWidgetHelper.scheduleExactRefresh(context, PrayerPillWidget::class.java, ACTION_REFRESH, 301, nextInfo.at + 1200L)
        } catch (e: Exception) {
            e.printStackTrace()
            PrayerWidgetHelper.scheduleExactRefresh(context, PrayerPillWidget::class.java, ACTION_REFRESH, 301, System.currentTimeMillis() + 15 * 60_000L)
        }

        mgr.updateAppWidget(ids, views)
    }
}
