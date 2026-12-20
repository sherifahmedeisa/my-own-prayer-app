package com.prayer.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.chrono.HijrahDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private var nextPrayerAt: Long = 0L
    private var prevPrayerAt: Long = 0L
    private var prevPrayerName: String = ""
    private var nextPrayerName: String = ""
    private var isUpdating = false
    private var currentTheme: String = "dark"
    private var currentTab: String = "prayers"
    private var use24Hour: Boolean = false
    private var cachedNearbyMosques: List<NearbyMosque> = emptyList()
    private val quoteTypes = listOf("dua", "quran", "hadith")
    private var currentQuoteType: String = "dua"

    private val themes = listOf("dark", "cream", "light")

    private val tickRunnable = object : Runnable {
        override fun run() {
            updateCountdown()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val sp = getSharedPreferences("prayer_cache", Context.MODE_PRIVATE)
        currentTheme = sp.getString("theme", "dark") ?: "dark"
        if (currentTheme !in themes) currentTheme = "dark"
        use24Hour = sp.getBoolean("hour24", false)
        currentQuoteType = sp.getString("quote_type", "dua") ?: "dua"

        setupListeners()
        applyTheme(currentTheme)
        switchTab("prayers")
        loadData()
        loadDailyQuote(forceRefresh = false)

        PrayerSyncJobService.scheduleDailySync(this)
        PrayerScheduler.scheduleReminders(this)
        if (LocationHelper.hasLocationPermission(this)) {
            LocationHelper.updateDeviceLocation(this)
        }
    }

    override fun onResume() {
        super.onResume()
        val sp = getSharedPreferences("prayer_cache", Context.MODE_PRIVATE)
        val savedTheme = sp.getString("theme", "dark") ?: "dark"
        if (savedTheme != currentTheme && savedTheme in themes) {
            currentTheme = savedTheme
            applyTheme(currentTheme)
        }
        use24Hour = sp.getBoolean("hour24", false)
        findViewById<Switch>(R.id.switch_hour24)?.isChecked = use24Hour
        loadData()
        PrayerLiveTickerService.updateAodNotification(this)
        PrayerNetworkMonitor.register(this) {
            runOnUiThread { loadData() }
        }
        handler.post(tickRunnable)
    }

    override fun onPause() {
        super.onPause()
        PrayerNetworkMonitor.unregister(this)
        handler.removeCallbacks(tickRunnable)
    }

    private fun setupListeners() {
        findViewById<View>(R.id.nav_prayers)?.setOnClickListener { switchTab("prayers") }
        findViewById<View>(R.id.nav_mosques)?.setOnClickListener { switchTab("mosques") }
        findViewById<View>(R.id.nav_settings)?.setOnClickListener { switchTab("settings") }

        findViewById<Button>(R.id.btn_add_widget)?.setOnClickListener { pinWidgetToHomeScreen(PrayerWidget::class.java, "Standard Countdown") }
        findViewById<Button>(R.id.btn_add_pill_widget)?.setOnClickListener { pinWidgetToHomeScreen(PrayerPillWidget::class.java, "Compact Pill") }
        findViewById<Button>(R.id.btn_add_quote_widget)?.setOnClickListener { pinWidgetToHomeScreen(PrayerQuoteWidget::class.java, "Daily Reminder") }
        findViewById<Button>(R.id.btn_sync)?.setOnClickListener { syncData() }
        findViewById<Button>(R.id.btn_location)?.setOnClickListener { detectLocationAndSync() }
        findViewById<Button>(R.id.btn_theme_toggle)?.setOnClickListener { cycleTheme() }

        findViewById<View>(R.id.card_nearest_mosque)?.setOnClickListener { switchTab("mosques") }
        findViewById<Button>(R.id.btn_view_mosques_map)?.setOnClickListener { openMosquesMap() }
        findViewById<Button>(R.id.btn_open_full_map)?.setOnClickListener { openMosquesMap() }

        findViewById<Button>(R.id.btn_quote_type)?.setOnClickListener {
            val nextIdx = (quoteTypes.indexOf(currentQuoteType) + 1) % quoteTypes.size
            currentQuoteType = quoteTypes[nextIdx]
            getSharedPreferences("prayer_cache", Context.MODE_PRIVATE)
                .edit().putString("quote_type", currentQuoteType).apply()
            findViewById<Button>(R.id.btn_quote_type)?.text = currentQuoteType.replaceFirstChar { it.uppercase() }
            loadDailyQuote(forceRefresh = false)
        }
        findViewById<Button>(R.id.btn_quote_next)?.setOnClickListener {
            loadDailyQuote(forceRefresh = true)
        }

        val switch24 = findViewById<Switch>(R.id.switch_hour24)
        switch24?.isChecked = use24Hour
        switch24?.setOnCheckedChangeListener { _, isChecked ->
            use24Hour = isChecked
            getSharedPreferences("prayer_cache", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("hour24", isChecked)
                .apply()
            PrayerWidgetHelper.refreshAllWidgets(this)
            loadData()
        }

        setupReminderControls()
    }

    private fun switchTab(tab: String) {
        currentTab = tab
        findViewById<View>(R.id.tab_prayers)?.visibility = if (tab == "prayers") View.VISIBLE else View.GONE
        findViewById<View>(R.id.tab_mosques)?.visibility = if (tab == "mosques") View.VISIBLE else View.GONE
        findViewById<View>(R.id.tab_settings)?.visibility = if (tab == "settings") View.VISIBLE else View.GONE
        findViewById<ScrollView>(R.id.root_scroll)?.scrollTo(0, 0)
        updateBottomNavStyles()
    }

    private fun updateBottomNavStyles() {
        val activePill = when (currentTheme) {
            "cream" -> R.drawable.nav_pill_active_cream
            "light" -> R.drawable.nav_pill_active_light
            else -> R.drawable.nav_pill_active
        }
        val colorGold = themeGold()
        val colorSecondary = themeTextSecondary()

        val items = listOf(
            Triple("prayers", R.id.nav_prayers, Pair(R.id.nav_icon_prayers, R.id.nav_label_prayers)),
            Triple("mosques", R.id.nav_mosques, Pair(R.id.nav_icon_mosques, R.id.nav_label_mosques)),
            Triple("settings", R.id.nav_settings, Pair(R.id.nav_icon_settings, R.id.nav_label_settings))
        )

        for ((name, containerId, pair) in items) {
            val isActive = name == currentTab
            val container = findViewById<View>(containerId)
            val icon = findViewById<ImageView>(pair.first)
            val label = findViewById<TextView>(pair.second)

            container?.setBackgroundResource(if (isActive) activePill else 0)
            icon?.alpha = if (isActive) 1.0f else 0.5f
            icon?.setColorFilter(if (isActive) colorGold else colorSecondary)
            label?.setTextColor(if (isActive) colorGold else colorSecondary)
        }
    }

    private fun openMosquesMap() {
        val lat = PrayerRepository.getLatitude(this)
        val lng = PrayerRepository.getLongitude(this)
        val intent = Intent(this, MosquesMapActivity::class.java).apply {
            putExtra("EXTRA_LAT", lat)
            putExtra("EXTRA_LNG", lng)
        }
        startActivity(intent)
    }

    private fun setupReminderControls() {
        val sp = getSharedPreferences(PrayerScheduler.PREFS_NAME, Context.MODE_PRIVATE)
        val switchMaster = findViewById<Switch>(R.id.switch_reminders_master)
        val switchBefore = findViewById<Switch>(R.id.switch_remind_before)
        val switchAfter = findViewById<Switch>(R.id.switch_remind_after)
        val switchHaptic = findViewById<Switch>(R.id.switch_haptic)
        val switchAod = findViewById<Switch>(R.id.switch_aod_ticker)
        val btnTest = findViewById<Button>(R.id.btn_test_reminder)

        val masterEnabled = sp.getBoolean(PrayerScheduler.KEY_REMINDERS_ENABLED, true)
        switchMaster?.isChecked = masterEnabled
        switchBefore?.isChecked = sp.getBoolean(PrayerScheduler.KEY_REMIND_BEFORE, true)
        switchAfter?.isChecked = sp.getBoolean(PrayerScheduler.KEY_REMIND_AFTER, true)
        switchHaptic?.isChecked = sp.getBoolean(PrayerScheduler.KEY_HAPTIC_ENABLED, true)
        switchAod?.isChecked = sp.getBoolean(PrayerLiveTickerService.KEY_AOD_ENABLED, false)

        fun updateSubswitches(enabled: Boolean) {
            switchBefore?.isEnabled = enabled
            switchAfter?.isEnabled = enabled
            switchHaptic?.isEnabled = enabled
        }
        updateSubswitches(masterEnabled)

        switchMaster?.setOnCheckedChangeListener { _, isChecked ->
            sp.edit().putBoolean(PrayerScheduler.KEY_REMINDERS_ENABLED, isChecked).apply()
            updateSubswitches(isChecked)
            if (isChecked) checkNotificationPermission()
            PrayerScheduler.scheduleReminders(this)
            Toast.makeText(this, if (isChecked) "Prayer Reminders Enabled" else "Prayer Reminders Disabled", Toast.LENGTH_SHORT).show()
        }

        switchBefore?.setOnCheckedChangeListener { _, isChecked ->
            sp.edit().putBoolean(PrayerScheduler.KEY_REMIND_BEFORE, isChecked).apply()
            PrayerScheduler.scheduleReminders(this)
        }

        switchAfter?.setOnCheckedChangeListener { _, isChecked ->
            sp.edit().putBoolean(PrayerScheduler.KEY_REMIND_AFTER, isChecked).apply()
            PrayerScheduler.scheduleReminders(this)
        }

        switchHaptic?.setOnCheckedChangeListener { _, isChecked ->
            sp.edit().putBoolean(PrayerScheduler.KEY_HAPTIC_ENABLED, isChecked).apply()
        }

        switchAod?.setOnCheckedChangeListener { _, isChecked ->
            sp.edit().putBoolean(PrayerLiveTickerService.KEY_AOD_ENABLED, isChecked).apply()
            if (isChecked) checkNotificationPermission()
            PrayerLiveTickerService.updateAodNotification(this)
            Toast.makeText(
                this,
                if (isChecked) "Lock Screen & AOD Ticker Enabled" else "Lock Screen & AOD Ticker Disabled",
                Toast.LENGTH_SHORT
            ).show()
        }

        btnTest?.setOnClickListener {
            checkNotificationPermission()
            sendBroadcast(Intent(this, PrayerNotificationReceiver::class.java).apply {
                action = PrayerScheduler.ACTION_PRAYER_BEFORE
                putExtra(PrayerScheduler.EXTRA_PRAYER_NAME, nextPrayerName.ifEmpty { "asr" })
                putExtra(PrayerScheduler.EXTRA_PRAYER_TIME, System.currentTimeMillis() + 15 * 60 * 1000L)
            })
            Toast.makeText(this, "Testing 15m reminder (notification & haptic)", Toast.LENGTH_SHORT).show()
        }
    }

    private fun checkNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }
    }

    private fun detectLocationAndSync() {
        if (!LocationHelper.hasLocationPermission(this)) {
            requestPermissions(
                arrayOf(
                    android.Manifest.permission.ACCESS_FINE_LOCATION,
                    android.Manifest.permission.ACCESS_COARSE_LOCATION
                ),
                201
            )
            return
        }

        val updated = LocationHelper.updateDeviceLocation(this)
        val city = PrayerRepository.getCityName(this)
        Toast.makeText(
            this,
            if (updated) "Location updated: $city" else "Current location: $city",
            Toast.LENGTH_SHORT
        ).show()
        syncData()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 201 && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            LocationHelper.updateDeviceLocation(this)
            Toast.makeText(this, "Location updated: ${PrayerRepository.getCityName(this)}", Toast.LENGTH_SHORT).show()
            syncData()
        }
    }

    private fun cycleTheme() {
        val nextIndex = (themes.indexOf(currentTheme) + 1) % themes.size
        currentTheme = themes[nextIndex]
        getSharedPreferences("prayer_cache", Context.MODE_PRIVATE)
            .edit()
            .putString("theme", currentTheme)
            .apply()

        applyTheme(currentTheme)
        PrayerWidgetHelper.refreshAllWidgets(this)
        loadData()
    }

    private fun themePage() = when (currentTheme) {
        "cream" -> Color.parseColor("#E9E0CB")
        "light" -> Color.parseColor("#EBEEE9")
        else -> Color.parseColor("#070B09")
    }

    private fun themeGold() = when (currentTheme) {
        "cream" -> Color.parseColor("#8A6D33")
        "light" -> Color.parseColor("#9A7416")
        else -> Color.parseColor("#F5C030")
    }

    private fun themeOnGold() = when (currentTheme) {
        "cream" -> Color.parseColor("#FBF7EE")
        "light" -> Color.parseColor("#FFFFFF")
        else -> Color.parseColor("#09100C")
    }

    private fun themeTextPrimary() = when (currentTheme) {
        "cream" -> Color.parseColor("#342817")
        "light" -> Color.parseColor("#151B18")
        else -> Color.parseColor("#F4F7F5")
    }

    private fun themeTextSecondary() = when (currentTheme) {
        "cream" -> Color.parseColor("#6B593D")
        "light" -> Color.parseColor("#4E5D55")
        else -> Color.parseColor("#93AD9D")
    }

    private fun themeTextMuted() = when (currentTheme) {
        "cream" -> Color.parseColor("#9A8666")
        "light" -> Color.parseColor("#7F8F86")
        else -> Color.parseColor("#5B7566")
    }

    private fun applyTheme(theme: String) {
        val isLightBar = (theme == "cream" || theme == "light")
        val colorPage = themePage()
        val colorGold = themeGold()
        val colorOnGold = themeOnGold()
        val colorTextPrimary = themeTextPrimary()
        val colorTextSecondary = themeTextSecondary()
        val colorTextMuted = themeTextMuted()

        val cardBg = when (theme) {
            "cream" -> R.drawable.card_bg_cream
            "light" -> R.drawable.card_bg_light
            else -> R.drawable.card_bg
        }
        val heroBg = when (theme) {
            "cream" -> R.drawable.hero_card_bg_cream
            "light" -> R.drawable.hero_card_bg_light
            else -> R.drawable.hero_card_bg
        }
        val badgeBg = when (theme) {
            "cream" -> R.drawable.badge_gold_bg_cream
            "light" -> R.drawable.badge_gold_bg_light
            else -> R.drawable.badge_gold_bg
        }
        val btnOutline = when (theme) {
            "cream" -> R.drawable.button_outline_bg_cream
            "light" -> R.drawable.button_outline_bg_light
            else -> R.drawable.button_outline_bg
        }
        val btnGold = when (theme) {
            "cream" -> R.drawable.button_gold_bg_cream
            "light" -> R.drawable.button_gold_bg_light
            else -> R.drawable.button_gold_bg
        }
        val navBg = when (theme) {
            "cream" -> R.drawable.bottom_nav_bg_cream
            "light" -> R.drawable.bottom_nav_bg_light
            else -> R.drawable.bottom_nav_bg
        }
        val progressDrawable = when (theme) {
            "cream" -> R.drawable.progress_gold_cream
            "light" -> R.drawable.progress_gold_light
            else -> R.drawable.progress_gold
        }
        val nextPill = when (theme) {
            "cream" -> R.drawable.pill_next_cream
            "light" -> R.drawable.pill_next_light
            else -> R.drawable.pill_next_dark
        }

        window.statusBarColor = colorPage
        window.navigationBarColor = colorPage
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            @Suppress("DEPRECATION")
            var flags = window.decorView.systemUiVisibility
            @Suppress("DEPRECATION")
            flags = if (isLightBar) flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = flags
        }

        findViewById<View>(R.id.root_layout)?.setBackgroundColor(colorPage)
        findViewById<View>(R.id.bottom_nav)?.setBackgroundResource(navBg)

        // Header
        findViewById<TextView>(R.id.tv_title)?.setTextColor(colorTextPrimary)
        findViewById<TextView>(R.id.tv_subtitle)?.setTextColor(colorTextSecondary)
        findViewById<Button>(R.id.btn_theme_toggle)?.apply {
            text = when (theme) {
                "cream" -> "Cream"
                "light" -> "Light"
                else -> "Dark"
            }
            setBackgroundResource(btnOutline)
            setTextColor(colorGold)
        }

        // Status pill bar
        findViewById<View>(R.id.status_pill_bar)?.setBackgroundResource(cardBg)
        findViewById<TextView>(R.id.tv_sync_badge)?.setTextColor(colorTextSecondary)
        findViewById<TextView>(R.id.tv_hijri_date)?.apply {
            setBackgroundResource(badgeBg)
            setTextColor(colorGold)
        }

        // Hero card
        findViewById<View>(R.id.card_hero)?.setBackgroundResource(heroBg)
        findViewById<TextView>(R.id.tv_hero_next_label)?.setTextColor(colorTextSecondary)
        findViewById<TextView>(R.id.tv_hero_prayer_name)?.setTextColor(colorTextPrimary)
        findViewById<TextView>(R.id.tv_hero_countdown)?.setTextColor(colorGold)
        findViewById<TextView>(R.id.tv_hero_prayer_time)?.setTextColor(colorTextSecondary)
        findViewById<ProgressBar>(R.id.progress_prayer)?.progressDrawable = getDrawable(progressDrawable)
        findViewById<TextView>(R.id.tv_prev_prayer)?.setTextColor(colorTextMuted)
        findViewById<TextView>(R.id.tv_elapsed_pct)?.setTextColor(colorTextMuted)

        // Schedule card
        findViewById<View>(R.id.card_schedule)?.setBackgroundResource(cardBg)
        findViewById<TextView>(R.id.tv_schedule_title)?.setTextColor(colorGold)
        findViewById<TextView>(R.id.tv_method_pill)?.setTextColor(colorTextMuted)

        listOf(R.id.badge_fajr, R.id.badge_dhuhr, R.id.badge_asr, R.id.badge_maghrib, R.id.badge_isha).forEach { id ->
            findViewById<TextView>(id)?.apply {
                setBackgroundResource(nextPill)
                setTextColor(colorOnGold)
            }
        }

        // Mosque banner & tab
        findViewById<View>(R.id.card_quote)?.setBackgroundResource(cardBg)
        findViewById<TextView>(R.id.tv_quote_title)?.setTextColor(colorGold)
        findViewById<TextView>(R.id.tv_quote_ar)?.setTextColor(colorGold)
        findViewById<TextView>(R.id.tv_quote_en)?.setTextColor(colorTextPrimary)
        findViewById<TextView>(R.id.tv_quote_source)?.setTextColor(colorTextMuted)
        findViewById<Button>(R.id.btn_quote_type)?.apply {
            text = currentQuoteType.replaceFirstChar { it.uppercase() }
            setBackgroundResource(btnOutline)
            setTextColor(colorGold)
        }
        findViewById<Button>(R.id.btn_quote_next)?.apply {
            setBackgroundResource(btnOutline)
            setTextColor(colorGold)
        }

        findViewById<View>(R.id.card_nearest_mosque)?.setBackgroundResource(cardBg)
        findViewById<ImageView>(R.id.img_banner_mosque)?.apply {
            setBackgroundResource(badgeBg)
            setColorFilter(colorGold)
        }
        findViewById<TextView>(R.id.tv_mosque_title)?.setTextColor(colorGold)
        findViewById<TextView>(R.id.tv_mosque_nearest_name)?.setTextColor(colorTextPrimary)
        findViewById<TextView>(R.id.tv_mosque_nearest_dist)?.setTextColor(colorTextSecondary)
        findViewById<Button>(R.id.btn_view_mosques_map)?.apply {
            setBackgroundResource(btnOutline)
            setTextColor(colorGold)
        }

        findViewById<View>(R.id.card_mosque_header)?.setBackgroundResource(heroBg)
        findViewById<TextView>(R.id.tv_mosques_tab_eyebrow)?.setTextColor(colorGold)
        findViewById<TextView>(R.id.tv_mosques_tab_title)?.setTextColor(colorTextPrimary)
        findViewById<TextView>(R.id.tv_mosques_tab_sub)?.setTextColor(colorTextSecondary)
        findViewById<Button>(R.id.btn_open_full_map)?.apply {
            setBackgroundResource(btnGold)
            setTextColor(colorOnGold)
        }
        findViewById<View>(R.id.card_nearby_list)?.setBackgroundResource(cardBg)
        findViewById<TextView>(R.id.tv_nearby_list_title)?.setTextColor(colorGold)

        // Settings cards
        findViewById<View>(R.id.card_reminders)?.setBackgroundResource(cardBg)
        findViewById<TextView>(R.id.tv_reminders_title)?.setTextColor(colorGold)
        findViewById<TextView>(R.id.tv_remind_master_label)?.setTextColor(colorTextPrimary)
        findViewById<TextView>(R.id.tv_remind_before_label)?.setTextColor(colorTextSecondary)
        findViewById<TextView>(R.id.tv_remind_after_label)?.setTextColor(colorTextSecondary)
        findViewById<TextView>(R.id.tv_haptic_label)?.setTextColor(colorTextSecondary)
        findViewById<TextView>(R.id.tv_aod_label)?.setTextColor(colorTextPrimary)
        findViewById<TextView>(R.id.tv_aod_sublabel)?.setTextColor(colorTextSecondary)
        findViewById<Button>(R.id.btn_test_reminder)?.apply {
            setBackgroundResource(btnOutline)
            setTextColor(colorGold)
        }

        findViewById<View>(R.id.card_widget)?.setBackgroundResource(cardBg)
        findViewById<TextView>(R.id.tv_widget_title)?.setTextColor(colorGold)
        findViewById<TextView>(R.id.tv_widget_desc)?.setTextColor(colorTextSecondary)
        findViewById<TextView>(R.id.tv_widget_note)?.setTextColor(colorTextMuted)
        findViewById<Button>(R.id.btn_add_widget)?.apply {
            setBackgroundResource(btnGold)
            setTextColor(colorOnGold)
        }
        findViewById<Button>(R.id.btn_add_pill_widget)?.apply {
            setBackgroundResource(btnOutline)
            setTextColor(colorGold)
        }
        findViewById<Button>(R.id.btn_add_quote_widget)?.apply {
            setBackgroundResource(btnOutline)
            setTextColor(colorGold)
        }

        findViewById<View>(R.id.card_actions)?.setBackgroundResource(cardBg)
        findViewById<TextView>(R.id.tv_display_title)?.setTextColor(colorGold)
        findViewById<TextView>(R.id.tv_hour24_label)?.setTextColor(colorTextSecondary)
        findViewById<Button>(R.id.btn_location)?.apply {
            setBackgroundResource(btnOutline)
            setTextColor(colorGold)
        }
        findViewById<Button>(R.id.btn_sync)?.apply {
            setBackgroundResource(btnOutline)
            setTextColor(colorGold)
        }
        findViewById<TextView>(R.id.tv_info)?.setTextColor(colorTextMuted)

        updateBottomNavStyles()
        renderNearbyMosquesList(cachedNearbyMosques)
    }

    private fun pinWidgetToHomeScreen(widgetClass: Class<*>, label: String) {
        val appWidgetManager = AppWidgetManager.getInstance(this)
        val provider = ComponentName(this, widgetClass)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && appWidgetManager.isRequestPinAppWidgetSupported) {
            appWidgetManager.requestPinAppWidget(provider, null, null)
            Toast.makeText(this, "Pinning $label widget...", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(
                this,
                "Long-press your home screen, tap Widgets, and choose $label.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun syncData() {
        val btn = findViewById<Button>(R.id.btn_sync)
        btn?.isEnabled = false
        btn?.text = "Syncing..."

        if (!PrayerRepository.isNetworkAvailable(this)) {
            PrayerSyncJobService.scheduleImmediateOnlineSync(this)
            val city = PrayerRepository.getCityName(this)
            btn?.isEnabled = true
            btn?.text = "Sync Now with UmmahAPI"
            Toast.makeText(this, "Offline: will sync for $city once online.", Toast.LENGTH_LONG).show()
            loadData()
            return
        }

        Thread {
            val today = LocalDate.now()
            LocationHelper.updateDeviceLocation(this)
            val dailySuccess = PrayerRepository.syncDaily(this, today)
            PrayerRepository.syncDaily(this, today.plusDays(1))
            val monthSuccess = PrayerRepository.syncMonth(this, today.year, today.monthValue)
            val success = dailySuccess || monthSuccess

            PrayerWidgetHelper.refreshAllWidgets(this)
            PrayerLiveTickerService.updateAodNotification(this)
            PrayerScheduler.scheduleReminders(this)

            runOnUiThread {
                btn?.isEnabled = true
                btn?.text = "Sync Now with UmmahAPI"
                val city = PrayerRepository.getCityName(this)
                Toast.makeText(
                    this,
                    if (success) "Synced with UmmahAPI for $city" else "Offline solar calculations active",
                    Toast.LENGTH_SHORT
                ).show()
                loadData()
            }
        }.start()
    }

    private fun loadData() {
        if (isUpdating) return
        isUpdating = true

        Thread {
            val now = System.currentTimeMillis()
            val today = LocalDate.now()
            val nextPrayerInfo = PrayerRepository.getNextPrayer(this, now)
            val yesterday = today.minusDays(1)
            val yesterdayIsha = PrayerRepository.getDayTimes(this, yesterday).times["isha"] ?: (now - 3600_000L)
            val syncStatus = PrayerRepository.getSyncStatusText(this)
            val mosques = MosqueRepository.findNearestMosques(
                this,
                PrayerRepository.getLatitude(this),
                PrayerRepository.getLongitude(this),
                limit = 5
            )

            runOnUiThread {
                cachedNearbyMosques = mosques
                displayData(today, nextPrayerInfo, yesterdayIsha, syncStatus)
                renderNearbyMosquesList(mosques)
                isUpdating = false
            }
        }.start()
    }

    private fun displayData(today: LocalDate, nextPrayer: NextPrayer, yesterdayIsha: Long, syncStatus: String) {
        val zone = ZoneId.systemDefault()
        val dateFormatter = DateTimeFormatter.ofPattern("EEE, d MMM yyyy", Locale.getDefault())
        val timeFormatter = DateTimeFormatter.ofPattern(if (use24Hour) "HH:mm" else "h:mm a")

        val colorGold = themeGold()
        val colorTextPrimary = themeTextPrimary()
        val colorTextMuted = themeTextMuted()
        val bgActiveCard = when (currentTheme) {
            "cream" -> R.drawable.card_active_bg_cream
            "light" -> R.drawable.card_active_bg_light
            else -> R.drawable.card_active_bg
        }

        val cityName = PrayerRepository.getCityName(this)
        val lat = PrayerRepository.getLatitude(this)
        val lng = PrayerRepository.getLongitude(this)
        findViewById<TextView>(R.id.tv_subtitle)?.text = "$cityName · ${today.format(dateFormatter)}"
        findViewById<TextView>(R.id.tv_sync_badge)?.text = syncStatus

        val hijriStr = runCatching {
            val h = HijrahDate.from(today)
            DateTimeFormatter.ofPattern("d MMM yyyy 'AH'", Locale.ENGLISH).format(h)
        }.getOrDefault("")
        findViewById<TextView>(R.id.tv_hijri_date)?.apply {
            text = hijriStr
            visibility = if (hijriStr.isNotEmpty()) View.VISIBLE else View.GONE
        }

        findViewById<TextView>(R.id.tv_info)?.text =
            "Location: $cityName (${String.format(Locale.US, "%.4f", lat)}, ${String.format(Locale.US, "%.4f", lng)})\nOffline solar fallback always active."

        nextPrayerAt = nextPrayer.at
        nextPrayerName = nextPrayer.name

        // Determine previous prayer for elapsed progress bar
        val schedule = nextPrayer.schedule
        val prayerIdx = PrayerConfig.PRAYERS.indexOf(nextPrayer.name)
        val now = System.currentTimeMillis()
        if (nextPrayer.name == "fajr" && (schedule["isha"] ?: 0L) < now) {
            prevPrayerName = "isha"
            prevPrayerAt = schedule["isha"] ?: yesterdayIsha
        } else if (prayerIdx > 0) {
            val prevKey = PrayerConfig.PRAYERS[prayerIdx - 1]
            prevPrayerName = prevKey
            prevPrayerAt = schedule[prevKey] ?: yesterdayIsha
        } else {
            prevPrayerName = "isha"
            prevPrayerAt = yesterdayIsha
        }

        val prevLabel = PrayerConfig.EN_NAMES[prevPrayerName] ?: prevPrayerName
        val prevStr = Instant.ofEpochMilli(prevPrayerAt).atZone(zone).format(timeFormatter)
        findViewById<TextView>(R.id.tv_prev_prayer)?.text = "Prev: $prevLabel · $prevStr"

        // Nearest mosque banner
        val nearest = cachedNearbyMosques.firstOrNull()
        if (nearest != null) {
            findViewById<TextView>(R.id.tv_mosque_nearest_name)?.text = nearest.name
            findViewById<TextView>(R.id.tv_mosque_nearest_dist)?.text = "${nearest.distanceMeters}m away · ~${nearest.walkMinutes} min walk"
        } else {
            findViewById<TextView>(R.id.tv_mosque_nearest_name)?.text = "Offline GIS Layer Ready"
            findViewById<TextView>(R.id.tv_mosque_nearest_dist)?.text = "7,213 Egyptian Mosques Indexed"
        }

        val enName = PrayerConfig.EN_NAMES[nextPrayer.name] ?: nextPrayer.name
        val arName = PrayerConfig.AR_NAMES[nextPrayer.name] ?: ""
        findViewById<TextView>(R.id.tv_hero_prayer_name)?.text = "$enName · $arName"

        val targetTimeStr = Instant.ofEpochMilli(nextPrayer.at).atZone(zone).format(timeFormatter)
        findViewById<TextView>(R.id.tv_hero_prayer_time)?.text = "at $targetTimeStr"

        updateCountdown()
        PrayerLiveTickerService.updateAodNotification(this)

        data class RowRef(val key: String, val rowId: Int, val nameId: Int, val timeId: Int, val badgeId: Int?)
        val rows = listOf(
            RowRef("fajr", R.id.row_fajr, R.id.name_fajr, R.id.time_fajr, R.id.badge_fajr),
            RowRef("sunrise", R.id.row_sunrise, R.id.name_sunrise, R.id.time_sunrise, null),
            RowRef("dhuhr", R.id.row_dhuhr, R.id.name_dhuhr, R.id.time_dhuhr, R.id.badge_dhuhr),
            RowRef("asr", R.id.row_asr, R.id.name_asr, R.id.time_asr, R.id.badge_asr),
            RowRef("maghrib", R.id.row_maghrib, R.id.name_maghrib, R.id.time_maghrib, R.id.badge_maghrib),
            RowRef("isha", R.id.row_isha, R.id.name_isha, R.id.time_isha, R.id.badge_isha)
        )

        for (r in rows) {
            val timeMs = schedule[r.key]
            val timeView = findViewById<TextView>(r.timeId)
            val nameView = findViewById<TextView>(r.nameId)
            val rowView = findViewById<View>(r.rowId)
            val badgeView = r.badgeId?.let { findViewById<View>(it) }

            timeView?.text = if (timeMs != null) {
                Instant.ofEpochMilli(timeMs).atZone(zone).format(timeFormatter)
            } else "--:--"

            val isActive = r.key == nextPrayer.name
            val isPassed = timeMs != null && timeMs < now && !isActive

            badgeView?.visibility = if (isActive) View.VISIBLE else View.GONE
            if (isActive) {
                rowView?.setBackgroundResource(bgActiveCard)
                nameView?.setTextColor(colorGold)
                timeView?.setTextColor(colorGold)
            } else if (isPassed || r.key == "sunrise") {
                rowView?.setBackgroundResource(0)
                nameView?.setTextColor(colorTextMuted)
                timeView?.setTextColor(colorTextMuted)
            } else {
                rowView?.setBackgroundResource(0)
                nameView?.setTextColor(colorTextPrimary)
                timeView?.setTextColor(colorTextPrimary)
            }
        }
    }

    private fun renderNearbyMosquesList(mosques: List<NearbyMosque>) {
        val container = findViewById<LinearLayout>(R.id.nearby_mosques_container) ?: return
        container.removeAllViews()

        val colorPrimary = themeTextPrimary()
        val colorSecondary = themeTextSecondary()
        val colorGold = themeGold()
        val btnOutline = when (currentTheme) {
            "cream" -> R.drawable.button_outline_bg_cream
            "light" -> R.drawable.button_outline_bg_light
            else -> R.drawable.button_outline_bg
        }

        if (mosques.isEmpty()) {
            val tv = TextView(this).apply {
                text = "No nearby mosques found for current coordinates."
                setTextColor(colorSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(8, 12, 8, 12)
            }
            container.addView(tv)
            return
        }

        val dp = resources.displayMetrics.density
        mosques.forEachIndexed { idx, m ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((10 * dp).roundToInt(), (10 * dp).roundToInt(), (10 * dp).roundToInt(), (10 * dp).roundToInt())
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.bottomMargin = (8 * dp).roundToInt()
                layoutParams = lp
                setBackgroundResource(btnOutline)
            }

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val title = TextView(this).apply {
                text = "${idx + 1}. ${m.name}"
                setTextColor(if (idx == 0) colorGold else colorPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.DEFAULT_BOLD
            }

            val meta = TextView(this).apply {
                text = "${m.distanceMeters}m · ~${m.walkMinutes} min walk · ${m.bearingDegrees.roundToInt()}°"
                setTextColor(colorSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            }

            textCol.addView(title)
            textCol.addView(meta)

            val navBtn = Button(this).apply {
                text = "Go"
                isAllCaps = false
                setTextColor(colorGold)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                setBackgroundResource(btnOutline)
                minimumWidth = 0
                minWidth = 0
                setPadding((14 * dp).roundToInt(), 0, (14 * dp).roundToInt(), 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    (34 * dp).roundToInt()
                ).apply { marginStart = (8 * dp).roundToInt() }
                setOnClickListener {
                    val geoUri = Uri.parse("geo:${m.lat},${m.lng}?q=${m.lat},${m.lng}(${Uri.encode(m.name)})")
                    try {
                        startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW, geoUri), "Navigate to ${m.name}"))
                    } catch (e: Exception) {
                        Toast.makeText(this@MainActivity, "No navigation app found", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            row.addView(textCol)
            row.addView(navBtn)
            container.addView(row)
        }
    }

    private fun updateCountdown() {
        if (nextPrayerAt <= 0) return
        val now = System.currentTimeMillis()
        val diffSeconds = (nextPrayerAt - now) / 1000

        if (diffSeconds <= 0) {
            findViewById<TextView>(R.id.tv_hero_countdown)?.text = "00:00:00"
            loadData()
            return
        }

        val hours = diffSeconds / 3600
        val minutes = (diffSeconds % 3600) / 60
        val seconds = diffSeconds % 60
        findViewById<TextView>(R.id.tv_hero_countdown)?.text =
            String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)

        val totalSpan = (nextPrayerAt - prevPrayerAt).coerceAtLeast(1L)
        val elapsed = (now - prevPrayerAt).coerceIn(0L, totalSpan)
        val pct = ((elapsed * 100L) / totalSpan).toInt()
        findViewById<ProgressBar>(R.id.progress_prayer)?.progress = pct
        findViewById<TextView>(R.id.tv_elapsed_pct)?.text = "$pct% elapsed"
    }

    private fun loadDailyQuote(forceRefresh: Boolean) {
        val sp = getSharedPreferences("prayer_cache", Context.MODE_PRIVATE)
        val today = LocalDate.now().toString()
        val type = currentQuoteType
        val cacheKey = "quote_${type}_$today"

        val fallback = when (type) {
            "quran" -> Triple("فَإِنَّ مَعَ الْعُسْرِ يُسْرًا", "For indeed, with hardship will be ease.", "Quran 94:5 · Ash-Sharh")
            "hadith" -> Triple("إِنَّمَا الأَعْمَالُ بِالنِّيَّاتِ", "Actions are judged by intentions, and every person will have what they intended.", "Sahih al-Bukhari 1")
            else -> Triple("رَبِّ زِدْنِي عِلْمًا", "My Lord, increase me in knowledge.", "Quran 20:114")
        }

        if (!forceRefresh) {
            val cached = sp.getString(cacheKey, null)
            if (cached != null) {
                runCatching {
                    val j = JSONObject(cached)
                    showQuote(j.optString("ar"), j.optString("en"), j.optString("src"))
                    return
                }
            }
        }

        if (!PrayerRepository.isNetworkAvailable(this)) {
            showQuote(fallback.first, fallback.second, "${fallback.third} (Offline)")
            return
        }

        Thread {
            val endpoint = when (type) {
                "quran" -> "/quran/random"
                "hadith" -> "/hadith/random"
                else -> "/duas/random"
            }
            val fetched = runCatching {
                val conn = (URL("${PrayerConfig.BASE_URL}$endpoint").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 6000
                    readTimeout = 6000
                    setRequestProperty("X-API-Key", PrayerConfig.API_KEY)
                    setRequestProperty("Accept", "application/json")
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                val root = JSONObject(body)
                if (!root.optBoolean("success", false)) return@runCatching null
                val data = root.optJSONObject("data") ?: return@runCatching null
                when (type) {
                    "quran" -> {
                        val s = data.optJSONObject("surah")
                        val v = data.optJSONObject("verse")
                        val tr = v?.optJSONObject("translations")
                        val ar = v?.optString("arabic", "") ?: ""
                        val en = tr?.optString("sahih_international", tr.optString("pickthall", "")) ?: ""
                        val src = "Quran ${v?.optString("verse_key", "")} · ${s?.optString("name_english", "")} · UmmahAPI"
                        Triple(ar, en, src)
                    }
                    "hadith" -> {
                        val ar = data.optString("arabic", "")
                        val en = data.optString("english", "")
                        val src = "${data.optString("collection_name", "Hadith")} #${data.optInt("hadithnumber", 0)} · UmmahAPI"
                        Triple(ar, en, src)
                    }
                    else -> {
                        val ar = data.optString("arabic", "")
                        val en = data.optString("translation", "")
                        val src = "${data.optString("title", "Dua")} · ${data.optString("reference", data.optString("source", ""))} · UmmahAPI"
                        Triple(ar, en, src)
                    }
                }
            }.getOrNull()

            runOnUiThread {
                if (fetched != null && (fetched.first.isNotEmpty() || fetched.second.isNotEmpty())) {
                    showQuote(fetched.first, fetched.second, fetched.third)
                    val json = JSONObject().apply {
                        put("ar", fetched.first)
                        put("en", fetched.second)
                        put("src", fetched.third)
                    }
                    sp.edit().putString(cacheKey, json.toString()).apply()
                    PrayerWidgetHelper.refreshAllWidgets(this)
                } else {
                    showQuote(fallback.first, fallback.second, "${fallback.third} (Offline)")
                }
            }
        }.start()
    }

    private fun showQuote(ar: String, en: String, src: String) {
        findViewById<TextView>(R.id.tv_quote_ar)?.text = ar
        findViewById<TextView>(R.id.tv_quote_en)?.text = en
        findViewById<TextView>(R.id.tv_quote_source)?.text = src
    }
}
