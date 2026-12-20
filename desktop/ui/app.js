/* Prayer Times Desktop Widget — Rust / Tauri v2 (Settings-First, Ultra-Low RAM, Zero Map) */
const invoke = (window.__TAURI__ && window.__TAURI__.core && window.__TAURI__.core.invoke)
  ? window.__TAURI__.core.invoke
  : async () => null;
const listen = (window.__TAURI__ && window.__TAURI__.event && window.__TAURI__.event.listen)
  ? window.__TAURI__.event.listen
  : async () => () => {};

const ORDER = ['fajr', 'sunrise', 'dhuhr', 'asr', 'maghrib', 'isha'];
const PRAYERS = ['fajr', 'dhuhr', 'asr', 'maghrib', 'isha'];
const EN = { fajr: 'Fajr', sunrise: 'Sunrise', dhuhr: 'Dhuhr', asr: 'Asr', maghrib: 'Maghrib', isha: 'Isha' };
const AR = { fajr: 'الفجر', sunrise: 'الشروق', dhuhr: 'الظهر', asr: 'العصر', maghrib: 'المغرب', isha: 'العشاء' };
const DAY_MS = 86400000;
const API_KEY = 'umh_3cce13d1ecd2356ee6ddd4ad30e2c8bd4b684a3f';

const $ = id => document.getElementById(id);
const pad = n => String(n).padStart(2, '0');
const dateKey = d => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;

// Avoid unnecessary DOM writes on 1s ticks (lower CPU & GC churn)
const lastText = Object.create(null);
function setText(id, val) {
  if (lastText[id] === val) return;
  const el = $(id);
  if (el) {
    el.textContent = val;
    lastText[id] = val;
  }
}

const state = {
  city: localStorage.getItem('dw_city') || 'Cairo, Egypt',
  lat: parseFloat(localStorage.getItem('dw_lat')) || 30.0444,
  lng: parseFloat(localStorage.getItem('dw_lng')) || 31.2357,
  theme: localStorage.getItem('dw_theme') || 'dark',
  opacity: parseInt(localStorage.getItem('dw_opacity') || '96', 10),
  hour24: localStorage.getItem('dw_hour24') === 'true',
  remindBefore: localStorage.getItem('dw_before') !== 'false',
  remindAfter: localStorage.getItem('dw_after') !== 'false',
  mode: 'settings',
  selectedMode: 'standard',
  selectedCorner: 'top-right',
  setupComplete: false,
  alwaysOnTop: true,
  clickThrough: false,
  autostart: false,
  visible: true,
  dayKey: '',
  dayTimes: null,
  tomKey: '',
  tomTimes: null,
  source: 'offline',
  fired: new Set(JSON.parse(localStorage.getItem('dw_fired') || '[]')),
  muted: new Set(JSON.parse(localStorage.getItem('dw_muted') || '[]'))
};

let tickTimer = null;
let lastTooltipMin = -1;

function scheduleTicker() {
  clearInterval(tickTimer);
  // While hidden to tray, check only every 30s for alerts & tray tooltip (near-zero CPU/RAM)
  const intervalMs = state.visible ? 1000 : 30000;
  tickTimer = setInterval(tick, intervalMs);
}

/* ---------------- OFFLINE SOLAR ENGINE ---------------- */
const OfflineSolar = {
  d2r: d => d * Math.PI / 180,
  r2d: r => r * 180 / Math.PI,
  fixAngle: a => { let r = a - 360 * Math.floor(a / 360); return r < 0 ? r + 360 : r; },
  fixHour: h => { let r = h - 24 * Math.floor(h / 24); return r < 0 ? r + 24 : r; },

  calculate(date, lat = state.lat, lng = state.lng, fajrAngle = 19.5, ishaAngle = 17.5, asrFactor = 1.0) {
    let y = date.getFullYear(), m = date.getMonth() + 1;
    const d = date.getDate();
    if (m <= 2) { y -= 1; m += 12; }
    const a = Math.floor(y / 100);
    const b = 2 - a + Math.floor(a / 4);
    const jd = Math.floor(365.25 * (y + 4716)) + Math.floor(30.6001 * (m + 1)) + d + b - 1524.5;
    const dj = jd - 2451545.0;
    const g = this.fixAngle(357.529 + 0.98560028 * dj);
    const q = this.fixAngle(280.459 + 0.98564736 * dj);
    const L = this.fixAngle(q + 1.915 * Math.sin(this.d2r(g)) + 0.020 * Math.sin(this.d2r(2 * g)));
    const e = 23.439 - 0.00000036 * dj;
    const dec = Math.asin(Math.sin(this.d2r(e)) * Math.sin(this.d2r(L)));
    const ra = this.fixAngle(this.r2d(Math.atan2(Math.cos(this.d2r(e)) * Math.sin(this.d2r(L)), Math.cos(this.d2r(L))))) / 15;
    let eqt = q / 15 - ra;
    if (eqt > 12) eqt -= 24;
    if (eqt < -12) eqt += 24;
    const tz = -date.getTimezoneOffset() / 60;
    const noon = this.fixHour(12 + tz - lng / 15 - eqt);
    const ha = alpha => {
      const c = (Math.sin(this.d2r(alpha)) - Math.sin(this.d2r(lat)) * Math.sin(dec)) / (Math.cos(this.d2r(lat)) * Math.cos(dec));
      if (c > 1 || c < -1) return 0;
      return this.r2d(Math.acos(c)) / 15;
    };
    const asrAlt = this.r2d(Math.atan(1 / (asrFactor + Math.tan(Math.abs(this.d2r(lat) - dec)))));
    const toMs = h => {
      const mins = Math.round(h * 60);
      const dt = new Date(date);
      dt.setHours(Math.floor(mins / 60) % 24, mins % 60, 0, 0);
      return dt.getTime();
    };
    return {
      fajr: toMs(noon - ha(-fajrAngle)),
      sunrise: toMs(noon - ha(-0.833)),
      dhuhr: toMs(noon + 1 / 60),
      asr: toMs(noon + ha(asrAlt)),
      maghrib: toMs(noon + ha(-0.833) + 1 / 60),
      isha: toMs(noon + ha(-ishaAngle))
    };
  }
};

/* ---------------- DATA SYNC ---------------- */
async function syncMonth(year, month) {
  if (!navigator.onLine) return false;
  try {
    const url = `https://www.ummahapi.com/api/prayer-times/month?lat=${state.lat}&lng=${state.lng}&month=${month}&year=${year}&method=Egyptian&madhab=Shafi&apikey=${API_KEY}`;
    const res = await fetch(url, { headers: { 'X-API-Key': API_KEY, 'Accept': 'application/json' } });
    if (!res.ok) return false;
    const json = await res.json();
    const list = Array.isArray(json.data) ? json.data : (json.data && json.data.days) || [];
    for (const item of list) {
      const ds = item.date;
      if (!ds) continue;
      const dt = item.prayer_datetimes || {};
      const pt = item.prayer_times || {};
      const times = {};
      for (const p of ORDER) {
        let ms = dt[p] ? Date.parse(dt[p]) : NaN;
        if (isNaN(ms) && pt[p]) {
          const [h, m] = pt[p].split(':').map(Number);
          const [yy, mo, da] = ds.split('-').map(Number);
          ms = new Date(yy, mo - 1, da, h, m).getTime();
        }
        if (!isNaN(ms)) times[p] = ms;
      }
      if (Object.keys(times).length >= 5) {
        localStorage.setItem(`dw_day_${ds}`, JSON.stringify({ times, source: 'api' }));
      }
    }
    return list.length > 0;
  } catch {
    return false;
  }
}

function getDay(date) {
  const ds = dateKey(date);
  try {
    const raw = localStorage.getItem(`dw_day_${ds}`);
    if (raw) {
      const parsed = JSON.parse(raw);
      if (parsed && parsed.times) return parsed;
    }
  } catch {}
  return { times: OfflineSolar.calculate(date), source: 'offline' };
}

function clearDayCache() {
  for (let i = localStorage.length - 1; i >= 0; i--) {
    const k = localStorage.key(i);
    if (k && k.startsWith('dw_day_')) localStorage.removeItem(k);
  }
  state.tomKey = '';
  state.tomTimes = null;
}

/* ---------------- FORMATTING & UI ---------------- */
function fmtTime(ms) {
  if (!ms) return '--:--';
  return new Date(ms).toLocaleTimeString([], {
    hour: state.hour24 ? '2-digit' : 'numeric',
    minute: '2-digit',
    hour12: !state.hour24
  });
}

function fmtHijri(date) {
  try {
    return new Intl.DateTimeFormat('en-u-ca-islamic', { day: 'numeric', month: 'short', year: 'numeric' }).format(date);
  } catch {
    return '';
  }
}

function applyThemeAndOpacity() {
  document.documentElement.dataset.theme = state.theme;
  const alpha = state.theme === 'glass'
    ? Math.max(0.28, (state.opacity / 100) * 0.72)
    : Math.max(0.35, state.opacity / 100);
  document.documentElement.style.setProperty('--widget-alpha', String(alpha));
  if ($('opacity-slider')) $('opacity-slider').value = String(state.opacity);
  setText('opacity-val', `${state.opacity}%`);
  document.querySelectorAll('#theme-seg .seg-btn').forEach(btn => {
    btn.classList.toggle('active', btn.dataset.theme === state.theme);
  });
}

function syncSettingsControls() {
  if ($('input-city')) $('input-city').value = state.city;
  if ($('input-lat')) $('input-lat').value = String(state.lat);
  if ($('input-lng')) $('input-lng').value = String(state.lng);
  if ($('chk-ontop')) $('chk-ontop').checked = state.alwaysOnTop;
  if ($('chk-hour24')) $('chk-hour24').checked = state.hour24;
  if ($('chk-before')) $('chk-before').checked = state.remindBefore;
  if ($('chk-after')) $('chk-after').checked = state.remindAfter;
  if ($('chk-autostart')) $('chk-autostart').checked = state.autostart;

  document.querySelectorAll('#mode-seg .seg-btn').forEach(btn => {
    btn.classList.toggle('active', btn.dataset.mode === state.selectedMode);
  });
  document.querySelectorAll('#corner-seg .seg-btn').forEach(btn => {
    btn.classList.toggle('active', btn.dataset.snap === state.selectedCorner);
  });

  if ($('settings-title')) {
    $('settings-title').textContent = state.setupComplete ? 'Prayer Times Settings' : 'First-Time Setup';
  }
  if ($('btn-back-main')) {
    $('btn-back-main').style.display = state.setupComplete ? 'inline-block' : 'none';
  }
  if ($('btn-start-widget')) {
    $('btn-start-widget').textContent = state.setupComplete ? 'Apply & Show Widget →' : 'Save & Start Widget →';
  }
}

function applyModeUI(mode) {
  state.mode = mode;
  if (mode !== 'settings') state.selectedMode = mode;
  document.documentElement.dataset.mode = mode;
  $('btn-mode-pill').classList.toggle('active', mode === 'pill');
  $('btn-mode-std').classList.toggle('active', mode === 'standard');
  if ($('btn-mode-quote')) $('btn-mode-quote').classList.toggle('active', mode === 'quote');
  $('btn-mode-exp').classList.toggle('active', mode === 'expanded');
  if (mode === 'settings') syncSettingsControls();
}

function renderSchedule() {
  const today = new Date();
  state.dayKey = dateKey(today);
  const d = getDay(today);
  state.dayTimes = d.times;
  state.source = d.source;

  setText('city-text', state.city);
  setText('hijri-text', fmtHijri(today));
  const dotColor = d.source === 'api' ? '#4ade80' : '#f5c030';
  if ($('sync-dot')) $('sync-dot').style.background = dotColor;
  if ($('vq-dot')) $('vq-dot').style.background = dotColor;

  $('prayer-strip').innerHTML = PRAYERS.map(p => `
    <div class="slot" id="slot-${p}">
      <div class="slot-name">${EN[p]}</div>
      <div class="slot-time">${fmtTime(state.dayTimes[p])}</div>
    </div>
  `).join('');

  $('full-schedule').innerHTML = ORDER.map(p => {
    const isSun = p === 'sunrise';
    const isMuted = state.muted.has(p);
    return `
      <div class="f-row${isSun ? ' sun' : ''}" id="frow-${p}">
        <div class="f-left"><span>${EN[p]}</span><span class="f-ar">${AR[p]}</span></div>
        <div class="f-right">
          <span class="f-badge" id="fbadge-${p}" style="display:none;">NEXT</span>
          <span>${fmtTime(state.dayTimes[p])}</span>
          ${isSun ? '' : `<button class="f-mute${isMuted ? ' muted' : ''}" data-p="${p}" title="Toggle alert">${isMuted ? '🔕' : '🔔'}</button>`}
        </div>
      </div>
    `;
  }).join('');

  $('full-schedule').querySelectorAll('.f-mute').forEach(btn => {
    btn.onclick = () => {
      const p = btn.dataset.p;
      if (state.muted.has(p)) state.muted.delete(p);
      else state.muted.add(p);
      localStorage.setItem('dw_muted', JSON.stringify([...state.muted]));
      renderSchedule();
    };
  });

  tick();
}

function getNextContext(now) {
  let next = null, prev = null;
  for (let i = 0; i < PRAYERS.length; i++) {
    const p = PRAYERS[i];
    if (state.dayTimes[p] > now) {
      next = { name: p, at: state.dayTimes[p] };
      if (i > 0) {
        const pp = PRAYERS[i - 1];
        prev = { name: pp, at: state.dayTimes[pp] };
      } else {
        prev = { name: 'isha', at: getDay(new Date(now - DAY_MS)).times.isha };
      }
      break;
    }
  }
  if (!next) {
    const tom = new Date(now + DAY_MS);
    const tk = dateKey(tom);
    if (state.tomKey !== tk || !state.tomTimes) {
      state.tomKey = tk;
      state.tomTimes = getDay(tom).times;
    }
    next = { name: 'fajr', at: state.tomTimes.fajr };
    prev = { name: 'isha', at: state.dayTimes.isha };
  }
  const span = Math.max(1, next.at - prev.at);
  const pct = Math.round((Math.min(span, Math.max(0, now - prev.at)) / span) * 100);
  return { next, prev, pct };
}

function notify(title, body) {
  invoke('send_prayer_notification', { title, body }).catch(() => {
    if ('Notification' in window && Notification.permission === 'granted') {
      new Notification(title, { body });
    }
  });
}

function persistFired() {
  try {
    localStorage.setItem('dw_fired', JSON.stringify([...state.fired].slice(-20)));
  } catch {}
}

function checkAlerts(now) {
  const offset = 15 * 60 * 1000;
  for (const p of PRAYERS) {
    if (state.muted.has(p)) continue;
    const t = state.dayTimes[p];
    if (!t) continue;

    const kb = `b_${p}_${t}`;
    if (state.remindBefore && !state.fired.has(kb) && now >= t - offset && now - (t - offset) <= 90_000) {
      state.fired.add(kb);
      persistFired();
      notify(`15 min to ${EN[p]} · ${AR[p]}`, `Time to prepare for ${EN[p]} prayer.`);
    }

    const ka = `a_${p}_${t}`;
    if (state.remindAfter && !state.fired.has(ka) && now >= t + offset && now - (t + offset) <= 90_000) {
      state.fired.add(ka);
      persistFired();
      notify(`15 min since ${EN[p]} · ${AR[p]}`, `Have you performed ${EN[p]} prayer?`);
    }
  }
}

function tick() {
  if (!state.dayTimes) return;
  const nowDate = new Date();
  if (dateKey(nowDate) !== state.dayKey) {
    renderSchedule();
    return;
  }
  const now = nowDate.getTime();
  const { next, pct } = getNextContext(now);
  const diffSec = Math.max(0, Math.floor((next.at - now) / 1000));
  const hh = pad(Math.floor(diffSec / 3600));
  const mm = pad(Math.floor((diffSec % 3600) / 60));
  const ss = pad(diffSec % 60);
  const countdown = `${hh}:${mm}:${ss}`;

  // Skip heavy DOM updates while hidden in tray or inside Settings
  if (state.visible && state.mode !== 'settings') {
    setText('next-en', EN[next.name]);
    setText('next-ar', AR[next.name]);
    setText('countdown', countdown);
    setText('target-time', `at ${fmtTime(next.at)}`);
    setText('elapsed-pct', `${pct}% elapsed`);
    if ($('progress-fill')) $('progress-fill').style.width = `${pct}%`;

    setText('pill-prayer', `${EN[next.name]} · ${AR[next.name]}`);
    setText('pill-countdown', countdown);
    setText('pill-at', fmtTime(next.at));
    if ($('pill-progress-fill')) $('pill-progress-fill').style.width = `${pct}%`;

    setText('vq-next-label', `${EN[next.name]} · ${fmtTime(next.at)}`);
    setText('vq-countdown', countdown);
    if ($('vq-progress-fill')) $('vq-progress-fill').style.width = `${pct}%`;

    $('widget-shell').classList.toggle('urgent', diffSec <= 900);

    PRAYERS.forEach(p => {
      const slot = $(`slot-${p}`);
      if (slot) {
        slot.classList.toggle('active', p === next.name);
        slot.classList.toggle('passed', state.dayTimes[p] < now && p !== next.name);
      }
    });

    ORDER.forEach(p => {
      const row = $(`frow-${p}`);
      const badge = $(`fbadge-${p}`);
      if (row) {
        row.classList.toggle('active', p === next.name);
        row.classList.toggle('passed', state.dayTimes[p] < now && p !== next.name);
      }
      if (badge) badge.style.display = p === next.name ? 'inline-block' : 'none';
    });
  }

  const minStamp = Math.floor(diffSec / 60);
  if (minStamp !== lastTooltipMin) {
    lastTooltipMin = minStamp;
    invoke('update_tray_tooltip', { text: `${EN[next.name]} in ${hh}:${mm} (${fmtTime(next.at)})` });
  }

  checkAlerts(now);
}

/* ---------------- DAILY QUOTE (UMMAHAPI) ---------------- */
const Q_TYPES = ['dua', 'quran', 'hadith'];
const Q_FALLBACK = {
  dua: { ar: 'رَبِّ زِدْنِي عِلْمًا', en: 'My Lord, increase me in knowledge.', src: 'Quran 20:114 (Offline)' },
  quran: { ar: 'فَإِنَّ مَعَ الْعُسْرِ يُسْرًا', en: 'For indeed, with hardship will be ease.', src: 'Quran 94:5 (Offline)' },
  hadith: { ar: 'إِنَّمَا الأَعْمَالُ بِالنِّيَّاتِ', en: 'Actions are judged by intentions.', src: 'Bukhari 1 (Offline)' }
};
let quoteType = localStorage.getItem('dw_qtype') || 'dua';

function renderQuote(q) {
  const typeLabel = quoteType[0].toUpperCase() + quoteType.slice(1);
  setText('q-ar', q.ar || '');
  setText('q-en', q.en || '');
  setText('q-src', q.src || 'UmmahAPI');
  setText('btn-q-type', typeLabel);
  setText('vq-ar', q.ar || '');
  setText('vq-en', q.en || '');
  setText('vq-src', q.src || 'UmmahAPI');
  setText('btn-vq-type', typeLabel);
}

async function loadQuote(force = false) {
  const key = `dw_quote_${quoteType}_${dateKey(new Date())}`;
  if (!force) {
    try {
      const c = JSON.parse(localStorage.getItem(key) || 'null');
      if (c && c.en) { renderQuote(c); return; }
    } catch {}
  }
  renderQuote(Q_FALLBACK[quoteType]);
  if (!navigator.onLine) return;
  try {
    const ep = quoteType === 'quran' ? '/quran/random' : quoteType === 'hadith' ? '/hadith/random' : '/duas/random';
    const res = await fetch(`https://www.ummahapi.com/api${ep}`, {
      headers: { 'X-API-Key': API_KEY, 'Accept': 'application/json' }
    });
    if (!res.ok) return;
    const j = await res.json();
    if (!j.success || !j.data) return;
    const d = j.data;
    let q;
    if (quoteType === 'quran') {
      const v = d.verse || {};
      const tr = v.translations || {};
      q = { ar: v.arabic || '', en: tr.sahih_international || tr.pickthall || '', src: `Quran ${v.verse_key || ''} · UmmahAPI` };
    } else if (quoteType === 'hadith') {
      q = { ar: d.arabic || '', en: d.english || '', src: `${d.collection_name || 'Hadith'} #${d.hadithnumber || ''} · UmmahAPI` };
    } else {
      q = { ar: d.arabic || '', en: d.translation || '', src: `${d.reference || d.source || d.title || 'Dua'} · UmmahAPI` };
    }
    if (q.ar || q.en) {
      renderQuote(q);
      localStorage.setItem(key, JSON.stringify(q));
    }
  } catch {}
}

function cycleQuoteType() {
  quoteType = Q_TYPES[(Q_TYPES.indexOf(quoteType) + 1) % Q_TYPES.length];
  localStorage.setItem('dw_qtype', quoteType);
  loadQuote(false);
}

/* ---------------- CONTROLS ---------------- */
function setMode(mode) {
  applyModeUI(mode);
  invoke('set_widget_mode', { mode });
}

$('btn-mode-pill').onclick = () => setMode('pill');
$('btn-mode-std').onclick = () => setMode('standard');
if ($('btn-mode-quote')) $('btn-mode-quote').onclick = () => setMode('quote');
$('btn-mode-exp').onclick = () => setMode('expanded');
$('btn-settings').onclick = () => setMode('settings');
$('btn-back-main').onclick = () => {
  invoke('start_widget', { mode: state.selectedMode, corner: null });
  applyModeUI(state.selectedMode);
};
$('btn-hide').onclick = () => invoke('hide_widget');
$('btn-quit').onclick = () => invoke('quit_app');

$('btn-pin').onclick = () => {
  state.alwaysOnTop = !state.alwaysOnTop;
  $('btn-pin').classList.toggle('active', state.alwaysOnTop);
  invoke('set_always_on_top_cmd', { onTop: state.alwaysOnTop });
};
$('btn-lock').onclick = () => invoke('toggle_click_through_cmd');

document.querySelectorAll('#mode-seg .seg-btn').forEach(btn => {
  btn.onclick = () => {
    state.selectedMode = btn.dataset.mode;
    syncSettingsControls();
  };
});

document.querySelectorAll('#theme-seg .seg-btn').forEach(btn => {
  btn.onclick = () => {
    state.theme = btn.dataset.theme;
    localStorage.setItem('dw_theme', state.theme);
    applyThemeAndOpacity();
  };
});

document.querySelectorAll('#corner-seg .seg-btn').forEach(btn => {
  btn.onclick = () => {
    state.selectedCorner = btn.dataset.snap;
    syncSettingsControls();
  };
});

$('opacity-slider').oninput = e => {
  state.opacity = parseInt(e.target.value, 10);
  localStorage.setItem('dw_opacity', String(state.opacity));
  applyThemeAndOpacity();
};

if ($('chk-ontop')) {
  $('chk-ontop').onchange = e => {
    state.alwaysOnTop = e.target.checked;
    $('btn-pin').classList.toggle('active', state.alwaysOnTop);
    invoke('set_always_on_top_cmd', { onTop: state.alwaysOnTop });
  };
}
$('chk-hour24').onchange = e => {
  state.hour24 = e.target.checked;
  localStorage.setItem('dw_hour24', String(state.hour24));
  renderSchedule();
};
$('chk-before').onchange = e => {
  state.remindBefore = e.target.checked;
  localStorage.setItem('dw_before', String(state.remindBefore));
};
$('chk-after').onchange = e => {
  state.remindAfter = e.target.checked;
  localStorage.setItem('dw_after', String(state.remindAfter));
};
$('chk-autostart').onchange = async e => {
  state.autostart = e.target.checked;
  await invoke('set_autostart_cmd', { enabled: state.autostart }).catch(() => {});
};

async function saveLocationAndSync() {
  state.city = $('input-city').value.trim() || state.city;
  state.lat = parseFloat($('input-lat').value) || state.lat;
  state.lng = parseFloat($('input-lng').value) || state.lng;
  localStorage.setItem('dw_city', state.city);
  localStorage.setItem('dw_lat', String(state.lat));
  localStorage.setItem('dw_lng', String(state.lng));
  clearDayCache();
  renderSchedule();
  const now = new Date();
  await syncMonth(now.getFullYear(), now.getMonth() + 1);
  renderSchedule();
}

$('btn-save-loc').onclick = saveLocationAndSync;

$('btn-start-widget').onclick = async () => {
  const newCity = $('input-city').value.trim();
  const newLat = parseFloat($('input-lat').value);
  const newLng = parseFloat($('input-lng').value);
  const locChanged = (newCity && newCity !== state.city) || (!isNaN(newLat) && newLat !== state.lat) || (!isNaN(newLng) && newLng !== state.lng);
  if (locChanged) {
    state.city = newCity || state.city;
    if (!isNaN(newLat)) state.lat = newLat;
    if (!isNaN(newLng)) state.lng = newLng;
    localStorage.setItem('dw_city', state.city);
    localStorage.setItem('dw_lat', String(state.lat));
    localStorage.setItem('dw_lng', String(state.lng));
    clearDayCache();
  }
  state.setupComplete = true;
  applyModeUI(state.selectedMode);
  renderSchedule();
  await invoke('start_widget', { mode: state.selectedMode, corner: state.selectedCorner });
  if (locChanged) {
    const now = new Date();
    syncMonth(now.getFullYear(), now.getMonth() + 1).then(ok => { if (ok) renderSchedule(); });
  }
  invoke('trim_memory');
};

$('btn-detect-loc').onclick = async () => {
  try {
    const res = await fetch('https://ipapi.co/json/');
    if (!res.ok) return;
    const j = await res.json();
    if (j.latitude && j.longitude) {
      $('input-lat').value = String(j.latitude);
      $('input-lng').value = String(j.longitude);
      $('input-city').value = [j.city, j.country_name].filter(Boolean).join(', ');
    }
  } catch {}
};

$('btn-test-notif').onclick = () => notify('⏰ 15 min to Asr · العصر', 'Desktop widget alerts are working.');
if ($('btn-q-type')) $('btn-q-type').onclick = cycleQuoteType;
if ($('btn-q-new')) $('btn-q-new').onclick = () => loadQuote(true);
if ($('btn-vq-type')) $('btn-vq-type').onclick = cycleQuoteType;
if ($('btn-vq-new')) $('btn-vq-new').onclick = () => loadQuote(true);

const urlMode = new URLSearchParams(location.search).get('mode');
const urlThemeParam = new URLSearchParams(location.search).get('theme');
if (urlThemeParam) state.theme = urlThemeParam;

/* ---------------- BOOTSTRAP ---------------- */
async function init() {
  applyThemeAndOpacity();
  let initialView = urlMode || 'settings';
  try {
    const [ws, view] = await Promise.all([
      invoke('get_widget_state'),
      invoke('get_initial_view')
    ]);
    if (ws) {
      state.selectedMode = ws.mode || 'standard';
      state.selectedCorner = ws.corner || 'top-right';
      state.setupComplete = !!ws.setup_complete;
      state.alwaysOnTop = ws.always_on_top !== false;
      state.clickThrough = !!ws.click_through;
      state.autostart = !!ws.autostart;
    }
    if (!urlMode && view) initialView = view;
  } catch {}

  applyModeUI(initialView);
  syncSettingsControls();
  $('btn-pin').classList.toggle('active', state.alwaysOnTop);
  $('btn-lock').textContent = state.clickThrough ? '🔒' : '🔓';
  $('widget-shell').classList.toggle('locked', state.clickThrough);

  listen('widget-mode-changed', e => {
    applyModeUI(e.payload);
    if (e.payload !== 'settings') tick();
  });
  listen('always-on-top-changed', e => {
    state.alwaysOnTop = !!e.payload;
    $('btn-pin').classList.toggle('active', state.alwaysOnTop);
    if ($('chk-ontop')) $('chk-ontop').checked = state.alwaysOnTop;
  });
  listen('click-through-changed', e => {
    state.clickThrough = !!e.payload;
    $('btn-lock').textContent = state.clickThrough ? '🔒' : '🔓';
    $('widget-shell').classList.toggle('locked', state.clickThrough);
  });
  listen('visibility-changed', e => {
    state.visible = !!e.payload;
    scheduleTicker();
    if (state.visible) tick();
  });

  renderSchedule();
  loadQuote(false);
  scheduleTicker();

  const now = new Date();
  syncMonth(now.getFullYear(), now.getMonth() + 1).then(ok => {
    if (ok) renderSchedule();
  });
}

init();
