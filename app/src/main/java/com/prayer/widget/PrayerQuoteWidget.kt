package com.prayer.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.widget.RemoteViews
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class PrayerQuoteWidget : AppWidgetProvider() {

    companion object {
        const val ACTION_REFRESH = "com.prayer.widget.ACTION_QUOTE_REFRESH"
        const val ACTION_NEXT_QUOTE = "com.prayer.widget.ACTION_QUOTE_NEXT"
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            AppWidgetManager.ACTION_APPWIDGET_UPDATE,
            ACTION_REFRESH,
            ACTION_NEXT_QUOTE,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_DATE_CHANGED -> {
                val forceQuote = intent.action == ACTION_NEXT_QUOTE
                val pendingResult = goAsync()
                val appContext = context.applicationContext
                Thread {
                    try {
                        refresh(appContext, forceQuote)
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
                refresh(appContext, false)
            } finally {
                pendingResult.finish()
            }
        }.start()
    }

    private fun resolveQuote(context: Context, forceFetch: Boolean): Triple<String, String, String> {
        val sp = context.getSharedPreferences("prayer_cache", Context.MODE_PRIVATE)
        val type = sp.getString("quote_type", "dua") ?: "dua"
        val cacheKey = "quote_${type}_${LocalDate.now()}"
        val fallback = when (type) {
            "quran" -> Triple("فَإِنَّ مَعَ الْعُسْرِ يُسْرًا", "For indeed, with hardship will be ease.", "Quran 94:5 · Offline")
            "hadith" -> Triple("إِنَّمَا الأَعْمَالُ بِالنِّيَّاتِ", "Actions are judged by intentions.", "Sahih al-Bukhari 1 · Offline")
            else -> Triple("رَبِّ زِدْنِي عِلْمًا", "My Lord, increase me in knowledge.", "Quran 20:114 · Offline")
        }

        if (!forceFetch) {
            sp.getString(cacheKey, null)?.let { raw ->
                runCatching {
                    val j = JSONObject(raw)
                    return Triple(j.optString("ar"), j.optString("en"), j.optString("src"))
                }
            }
        }

        if (!PrayerRepository.isNetworkAvailable(context)) return fallback

        val endpoint = when (type) {
            "quran" -> "/quran/random"
            "hadith" -> "/hadith/random"
            else -> "/duas/random"
        }
        val fetched = runCatching {
            val conn = (URL("${PrayerConfig.BASE_URL}$endpoint").openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                setRequestProperty("X-API-Key", PrayerConfig.API_KEY)
                setRequestProperty("Accept", "application/json")
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val root = JSONObject(body)
            if (!root.optBoolean("success", false)) return@runCatching null
            val d = root.optJSONObject("data") ?: return@runCatching null
            when (type) {
                "quran" -> {
                    val v = d.optJSONObject("verse")
                    val tr = v?.optJSONObject("translations")
                    Triple(
                        v?.optString("arabic", "") ?: "",
                        tr?.optString("sahih_international", tr.optString("pickthall", "")) ?: "",
                        "Quran ${v?.optString("verse_key", "")} · UmmahAPI"
                    )
                }
                "hadith" -> Triple(
                    d.optString("arabic", ""),
                    d.optString("english", ""),
                    "${d.optString("collection_name", "Hadith")} #${d.optInt("hadithnumber", 0)} · UmmahAPI"
                )
                else -> Triple(
                    d.optString("arabic", ""),
                    d.optString("translation", ""),
                    "${d.optString("reference", d.optString("source", "Dua"))} · UmmahAPI"
                )
            }
        }.getOrNull()

        return if (fetched != null && (fetched.first.isNotEmpty() || fetched.second.isNotEmpty())) {
            val j = JSONObject().apply {
                put("ar", fetched.first)
                put("en", fetched.second)
                put("src", fetched.third)
            }
            sp.edit().putString(cacheKey, j.toString()).apply()
            fetched
        } else {
            fallback
        }
    }

    private fun refresh(context: Context, forceQuote: Boolean) {
        val mgr = AppWidgetManager.getInstance(context)
        val ids = mgr.getAppWidgetIds(ComponentName(context, PrayerQuoteWidget::class.java))
        if (ids.isEmpty()) return

        val p = PrayerWidgetHelper.palette(context)
        val use24 = PrayerWidgetHelper.is24Hour(context)
        val views = RemoteViews(context.packageName, R.layout.widget_quote)

        views.setOnClickPendingIntent(R.id.quote_widget_root, PrayerWidgetHelper.openAppPendingIntent(context, 400))
        views.setOnClickPendingIntent(
            R.id.qw_refresh,
            PrayerWidgetHelper.refreshBroadcast(context, PrayerQuoteWidget::class.java, ACTION_NEXT_QUOTE, 401)
        )

        views.setInt(R.id.quote_widget_root, "setBackgroundResource", p.cardBg)
        views.setTextColor(R.id.qw_next_label, p.colorTextSecondary)
        views.setTextColor(R.id.qw_count, p.colorGold)
        views.setTextColor(R.id.qw_refresh, p.colorGold)
        views.setTextColor(R.id.qw_arabic, p.colorGold)
        views.setTextColor(R.id.qw_english, p.colorTextPrimary)
        views.setTextColor(R.id.qw_source, p.colorTextMuted)

        val (ar, en, src) = resolveQuote(context, forceQuote)
        views.setTextViewText(R.id.qw_arabic, ar)
        views.setTextViewText(R.id.qw_english, en)
        views.setTextViewText(R.id.qw_source, src)

        try {
            val now = System.currentTimeMillis()
            val nextInfo = PrayerRepository.getNextPrayer(context, now)
            val enName = PrayerConfig.EN_NAMES[nextInfo.name] ?: nextInfo.name
            val fmt = DateTimeFormatter.ofPattern(if (use24) "HH:mm" else "h:mm a")
            val timeStr = Instant.ofEpochMilli(nextInfo.at).atZone(ZoneId.systemDefault()).format(fmt)

            views.setTextViewText(R.id.qw_next_label, "$enName · $timeStr")
            views.setChronometerCountDown(R.id.qw_count, true)
            views.setChronometer(R.id.qw_count, SystemClock.elapsedRealtime() + (nextInfo.at - now), null, true)

            PrayerWidgetHelper.scheduleExactRefresh(context, PrayerQuoteWidget::class.java, ACTION_REFRESH, 402, nextInfo.at + 1200L)
        } catch (e: Exception) {
            e.printStackTrace()
        }

        mgr.updateAppWidget(ids, views)
    }
}
