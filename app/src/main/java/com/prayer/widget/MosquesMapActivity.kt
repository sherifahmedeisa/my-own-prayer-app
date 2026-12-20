package com.prayer.widget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import kotlin.math.roundToInt

class MosquesMapActivity : Activity(), SensorEventListener {

    private lateinit var webView: WebView
    private lateinit var sensorManager: SensorManager
    private var rotationSensor: Sensor? = null
    private var userLat: Double = PrayerConfig.LAT
    private var userLng: Double = PrayerConfig.LNG
    private var pinLabel: String = ""
    private var isCustomPin: Boolean = false
    private var nearestMosque: NearbyMosque? = null
    private var currentHeading: Float = 0f
    private var currentTheme: String = "dark"

    private val offlineAreas = listOf(
        Triple("Downtown", 30.0444, 31.2357),
        Triple("Al-Azhar", 30.0457, 31.2627),
        Triple("Zamalek", 30.0609, 31.2197),
        Triple("Dokki", 30.0385, 31.2121),
        Triple("Mohandessin", 30.0561, 31.2001),
        Triple("Giza", 30.0131, 31.2089),
        Triple("Faisal", 30.0080, 31.1680),
        Triple("Haram", 29.9922, 31.1489),
        Triple("Shubra", 30.0970, 31.2450),
        Triple("Nasr City", 30.0511, 31.3450),
        Triple("Heliopolis", 30.0866, 31.3225),
        Triple("Maadi", 29.9602, 31.2569),
        Triple("Helwan", 29.8419, 31.3342)
    )

    inner class PinDropBridge {
        @JavascriptInterface
        fun onPinDropped(lat: Double, lng: Double) {
            userLat = lat
            userLng = lng
            pinLabel = String.format(Locale.US, "%.4f, %.4f", lat, lng)
            isCustomPin = true
            queryAndPushMosques(lat, lng, recenter = false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_mosques_map)

        val sp = getSharedPreferences("prayer_cache", Context.MODE_PRIVATE)
        currentTheme = sp.getString("theme", "dark") ?: "dark"

        userLat = intent.getDoubleExtra("EXTRA_LAT", PrayerRepository.getLatitude(this))
        userLng = intent.getDoubleExtra("EXTRA_LNG", PrayerRepository.getLongitude(this))

        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

        setupUI()
        loadNearestMosques()
    }

    private fun setupUI() {
        val isCream = currentTheme == "cream"
        val isLight = currentTheme == "light"

        val pageBg = when {
            isCream -> Color.parseColor("#E9E0CB")
            isLight -> Color.parseColor("#EBEEE9")
            else -> Color.parseColor("#070B09")
        }
        val headerBg = when {
            isCream -> Color.parseColor("#FBF7EE")
            isLight -> Color.parseColor("#FFFFFF")
            else -> Color.parseColor("#0C1411")
        }
        val goldColor = when {
            isCream -> Color.parseColor("#8A6D33")
            isLight -> Color.parseColor("#9A7416")
            else -> Color.parseColor("#F5C030")
        }
        val onGold = when {
            isCream -> Color.parseColor("#FBF7EE")
            isLight -> Color.parseColor("#FFFFFF")
            else -> Color.parseColor("#09100C")
        }
        val textPrimary = when {
            isCream -> Color.parseColor("#342817")
            isLight -> Color.parseColor("#151B18")
            else -> Color.parseColor("#F4F7F5")
        }
        val textSecondary = when {
            isCream -> Color.parseColor("#6B593D")
            isLight -> Color.parseColor("#4E5D55")
            else -> Color.parseColor("#93AD9D")
        }
        val cardBg = when {
            isCream -> R.drawable.card_bg_cream
            isLight -> R.drawable.card_bg_light
            else -> R.drawable.card_bg
        }
        val badgeBg = when {
            isCream -> R.drawable.badge_gold_bg_cream
            isLight -> R.drawable.badge_gold_bg_light
            else -> R.drawable.badge_gold_bg
        }
        val btnGold = when {
            isCream -> R.drawable.button_gold_bg_cream
            isLight -> R.drawable.button_gold_bg_light
            else -> R.drawable.button_gold_bg
        }
        val btnOutline = when {
            isCream -> R.drawable.button_outline_bg_cream
            isLight -> R.drawable.button_outline_bg_light
            else -> R.drawable.button_outline_bg
        }

        window.statusBarColor = headerBg
        window.navigationBarColor = pageBg
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            @Suppress("DEPRECATION")
            var flags = window.decorView.systemUiVisibility
            @Suppress("DEPRECATION")
            flags = if (isCream || isLight) flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = flags
        }

        findViewById<View>(R.id.map_root)?.setBackgroundColor(pageBg)
        findViewById<View>(R.id.map_header)?.setBackgroundColor(headerBg)
        findViewById<View>(R.id.area_chips_scroll)?.setBackgroundColor(headerBg)
        findViewById<Button>(R.id.btn_back)?.apply {
            setTextColor(goldColor)
            setOnClickListener { finish() }
        }
        findViewById<TextView>(R.id.tv_map_title)?.setTextColor(goldColor)
        findViewById<TextView>(R.id.tv_map_subtitle)?.setTextColor(textSecondary)
        findViewById<TextView>(R.id.tv_pin_hint)?.apply {
            setBackgroundResource(badgeBg)
            setTextColor(goldColor)
        }
        findViewById<View>(R.id.compass_card)?.setBackgroundResource(cardBg)
        findViewById<ImageView>(R.id.img_compass_arrow)?.setColorFilter(goldColor)
        findViewById<View>(R.id.card_nearest_summary)?.setBackgroundResource(cardBg)
        findViewById<TextView>(R.id.tv_nearest_name)?.setTextColor(textPrimary)
        findViewById<TextView>(R.id.tv_nearest_dist)?.setTextColor(goldColor)
        findViewById<TextView>(R.id.tv_nearest_sub)?.setTextColor(textSecondary)

        findViewById<Button>(R.id.btn_use_pin_prayers)?.apply {
            setBackgroundResource(btnOutline)
            setTextColor(goldColor)
            setOnClickListener {
                val city = pinLabel.ifEmpty { String.format(Locale.US, "%.4f, %.4f", userLat, userLng) }
                PrayerRepository.setLocation(this@MosquesMapActivity, userLat, userLng, city)
                PrayerWidgetHelper.refreshAllWidgets(this@MosquesMapActivity)
                Toast.makeText(this@MosquesMapActivity, "Saved pin as location: $city", Toast.LENGTH_SHORT).show()
                visibility = View.GONE
            }
        }

        // Populate 1-tap offline Egyptian area chips
        val chipsRow = findViewById<LinearLayout>(R.id.area_chips_row)
        chipsRow?.removeAllViews()
        val dp = resources.displayMetrics.density
        for ((name, lat, lng) in offlineAreas) {
            val chip = Button(this).apply {
                text = name
                isAllCaps = false
                setTextColor(goldColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setBackgroundResource(btnOutline)
                minimumWidth = 0
                minWidth = 0
                setPadding((12 * dp).roundToInt(), 0, (12 * dp).roundToInt(), 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    (30 * dp).roundToInt()
                ).apply { marginEnd = (6 * dp).roundToInt() }
                setOnClickListener {
                    userLat = lat
                    userLng = lng
                    pinLabel = name
                    isCustomPin = true
                    queryAndPushMosques(lat, lng, recenter = true)
                }
            }
            chipsRow?.addView(chip)
        }

        webView = findViewById(R.id.webview_map)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.allowFileAccess = true
        webView.addJavascriptInterface(PinDropBridge(), "AndroidPin")
        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                updateMapMarkers()
            }
        }

        findViewById<Button>(R.id.btn_open_external_nav)?.apply {
            setBackgroundResource(btnGold)
            setTextColor(onGold)
            setOnClickListener {
                nearestMosque?.let { m -> launchOfflineNavigation(m.lat, m.lng, m.name) }
            }
        }
    }

    private fun queryAndPushMosques(lat: Double, lng: Double, recenter: Boolean) {
        Thread {
            val list = MosqueRepository.findNearestMosques(this, lat, lng, limit = 5)
            nearestMosque = list.firstOrNull()
            val json = buildMosquesJson(list)

            runOnUiThread {
                updateSummaryUI(nearestMosque)
                if (isCustomPin) {
                    findViewById<Button>(R.id.btn_use_pin_prayers)?.visibility = View.VISIBLE
                    findViewById<TextView>(R.id.tv_map_subtitle)?.text = "Private pin: $pinLabel"
                }
                webView.evaluateJavascript("if (window.updateMosquesFromNative) updateMosquesFromNative($lat, $lng, $json, $recenter);", null)
            }
        }.start()
    }

    private fun updateSummaryUI(m: NearbyMosque?) {
        if (m == null) return
        findViewById<TextView>(R.id.tv_nearest_name)?.text = m.name
        findViewById<TextView>(R.id.tv_nearest_dist)?.text = "${m.distanceMeters}m · ~${m.walkMinutes} min walk"
        findViewById<TextView>(R.id.tv_nearest_sub)?.text =
            if (isCustomPin) "From dropped pin · Offline GIS" else "Nearest Mosque · أقرب مسجد إليك"
        findViewById<View>(R.id.card_nearest_summary)?.visibility = View.VISIBLE
    }

    private fun loadNearestMosques() {
        Thread {
            val list = MosqueRepository.findNearestMosques(this, userLat, userLng, limit = 5)
            nearestMosque = list.firstOrNull()

            runOnUiThread {
                updateSummaryUI(nearestMosque)
                val mapHtml = buildMapHtml(userLat, userLng, list)
                webView.loadDataWithBaseURL("file:///android_asset/", mapHtml, "text/html", "utf-8", null)
            }
        }.start()
    }

    private fun updateMapMarkers() {
        nearestMosque?.let { m ->
            webView.evaluateJavascript("if (window.focusMosque) focusMosque(${m.lat}, ${m.lng});", null)
        }
    }

    private fun launchOfflineNavigation(lat: Double, lng: Double, label: String) {
        val geoUri = Uri.parse("geo:$lat,$lng?q=$lat,$lng(${Uri.encode(label)})")
        val chooser = Intent.createChooser(Intent(Intent.ACTION_VIEW, geoUri), "Navigate to $label")
        try {
            startActivity(chooser)
        } catch (e: Exception) {
            Toast.makeText(this, "No navigation app found", Toast.LENGTH_SHORT).show()
        }
    }

    private fun escapeJs(s: String): String {
        return s.replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", " ")
            .replace("\r", " ")
    }

    private fun buildMosquesJson(mosques: List<NearbyMosque>): String {
        return "[" + mosques.joinToString(",") { m ->
            """{"id":${m.id},"name":"${escapeJs(m.name)}","lat":${m.lat},"lng":${m.lng},"dist":${m.distanceMeters},"walk":${m.walkMinutes}}"""
        } + "]"
    }

    private fun buildMapHtml(uLat: Double, uLng: Double, mosques: List<NearbyMosque>): String {
        val isCream = currentTheme == "cream"
        val isLight = currentTheme == "light"

        val bgHex = when {
            isCream -> "#F5EFE1"
            isLight -> "#F7F8F6"
            else -> "#0C1411"
        }
        val goldHex = when {
            isCream -> "#8A6D33"
            isLight -> "#9A7416"
            else -> "#F5C030"
        }
        val cardHex = when {
            isCream -> "#FBF7EE"
            isLight -> "#FFFFFF"
            else -> "#121D18"
        }
        val textHex = when {
            isCream -> "#342817"
            isLight -> "#151B18"
            else -> "#F4F7F5"
        }
        val tileFilter = when {
            isCream -> "filter: sepia(0.24) brightness(0.97);"
            isLight -> ""
            else -> "filter: invert(1) hue-rotate(180deg) brightness(0.86) contrast(0.92) saturate(0.75);"
        }

        val mosquesJson = buildMosquesJson(mosques)

        return """
        <!DOCTYPE html>
        <html>
        <head>
          <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
          <link rel="stylesheet" href="leaflet.css" />
          <script src="leaflet.js"></script>
          <style>
            html, body { height:100%; margin:0; padding:0; background:$bgHex; font-family:system-ui, sans-serif; }
            #map { width:100%; height:100%; background:$bgHex; }
            .leaflet-tile-pane { $tileFilter }
            .leaflet-popup-content-wrapper {
              background: $cardHex;
              color: $textHex;
              border: 1px solid $goldHex;
              border-radius: 12px;
              box-shadow: 0 8px 24px rgba(0,0,0,0.45);
            }
            .leaflet-popup-tip { background: $cardHex; }
            .popup-title { font-weight: bold; font-size: 14px; color: $goldHex; margin-bottom: 3px; }
            .popup-dist { font-size: 12px; opacity: 0.9; }
            .drop-pin {
              width: 32px; height: 32px; border-radius: 50% 50% 50% 4px;
              transform: rotate(-45deg); background: $goldHex; border: 2.5px solid white;
              box-shadow: 0 6px 16px rgba(0,0,0,0.45); display: flex; align-items: center; justify-content: center;
            }
            .drop-pin::after {
              content: ''; width: 10px; height: 10px; border-radius: 50%; background: #09100C; transform: rotate(45deg);
            }
            .mosque-pin {
              background: $goldHex; color: #09100C; border-radius: 50%;
              width: 28px; height: 28px; display: flex; align-items: center; justify-content: center;
              font-size: 14px; border: 2px solid white; box-shadow: 0 4px 12px rgba(0,0,0,0.4);
            }
            .mosque-pin.nearest { background: #10b981; }
          </style>
        </head>
        <body>
          <div id="map"></div>
          <script>
            let curLat = $uLat;
            let curLng = $uLng;
            let mosques = $mosquesJson;

            const map = L.map('map', { zoomControl: false }).setView([curLat, curLng], 16);

            L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
              maxZoom: 19,
              attribution: '© OpenStreetMap'
            }).addTo(map);

            const pinIcon = L.divIcon({
              className: 'drop-pin-wrap',
              html: '<div class="drop-pin"></div>',
              iconSize: [32, 32],
              iconAnchor: [16, 30]
            });

            const pinMarker = L.marker([curLat, curLng], { icon: pinIcon, draggable: true, zIndexOffset: 1000 }).addTo(map);
            pinMarker.on('dragend', e => {
              const ll = e.target.getLatLng();
              if (window.AndroidPin) window.AndroidPin.onPinDropped(ll.lat, ll.lng);
            });

            map.on('click', e => {
              pinMarker.setLatLng(e.latlng);
              if (window.AndroidPin) window.AndroidPin.onPinDropped(e.latlng.lat, e.latlng.lng);
            });

            const markersLayer = L.layerGroup().addTo(map);
            const pathLine = L.polyline([], {
              color: '$goldHex',
              weight: 4,
              dashArray: '8, 8',
              opacity: 0.92
            }).addTo(map);

            function renderAll(fit) {
              markersLayer.clearLayers();
              if (mosques.length > 0) {
                const nearest = mosques[0];
                pathLine.setLatLngs([[curLat, curLng], [nearest.lat, nearest.lng]]);
              } else {
                pathLine.setLatLngs([]);
              }

              mosques.forEach((m, idx) => {
                const isNearest = idx === 0;
                const icon = L.divIcon({
                  className: isNearest ? 'mosque-pin nearest' : 'mosque-pin',
                  html: '🕌',
                  iconSize: [28, 28],
                  iconAnchor: [14, 14]
                });
                const marker = L.marker([m.lat, m.lng], { icon }).addTo(markersLayer);
                marker.bindPopup(
                  '<div class="popup-title">' + m.name + '</div>' +
                  '<div class="popup-dist">' + m.dist + 'm (~' + m.walk + ' min walk)</div>'
                );
                if (isNearest) marker.openPopup();
              });

              if (fit && mosques.length > 0) {
                const bounds = L.latLngBounds([[curLat, curLng], [mosques[0].lat, mosques[0].lng]]);
                map.fitBounds(bounds, { padding: [45, 45], maxZoom: 17 });
              }
            }

            renderAll(false);

            window.focusMosque = function(lat, lng) {
              if (mosques.length > 0) {
                const bounds = L.latLngBounds([[curLat, curLng], [lat, lng]]);
                map.fitBounds(bounds, { padding: [45, 45], maxZoom: 17 });
              } else {
                map.setView([lat, lng], 16);
              }
            };

            window.updateMosquesFromNative = function(lat, lng, newList, recenter) {
              curLat = lat;
              curLng = lng;
              pinMarker.setLatLng([lat, lng]);
              mosques = newList || [];
              renderAll(!!recenter);
            };
          </script>
        </body>
        </html>
        """.trimIndent()
    }

    override fun onResume() {
        super.onResume()
        rotationSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    override fun onPause() {
        super.onPause()
        sensorManager.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null || nearestMosque == null) return
        if (event.sensor.type == Sensor.TYPE_ROTATION_VECTOR) {
            val rotationMatrix = FloatArray(9)
            SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
            val orientation = FloatArray(3)
            SensorManager.getOrientation(rotationMatrix, orientation)
            val azimuthDeg = (Math.toDegrees(orientation[0].toDouble()) + 360.0) % 360.0
            currentHeading = azimuthDeg.toFloat()

            val bearingToMosque = nearestMosque!!.bearingDegrees
            val relativeBearing = (bearingToMosque - currentHeading + 360f) % 360f
            findViewById<ImageView>(R.id.img_compass_arrow)?.rotation = relativeBearing
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
