use serde::{Deserialize, Serialize};
use std::fs;
use std::path::PathBuf;
use std::sync::Mutex;
use tauri::{
    menu::{Menu, MenuItem, PredefinedMenuItem},
    tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent},
    AppHandle, Emitter, LogicalPosition, LogicalSize, Manager, PhysicalPosition,
};
use tauri_plugin_autostart::{MacosLauncher, ManagerExt};
use tauri_plugin_global_shortcut::{Code, GlobalShortcutExt, Modifiers, Shortcut, ShortcutState};
use tauri_plugin_notification::NotificationExt;

#[derive(Debug, Clone, Serialize, Deserialize)]
struct WidgetState {
    mode: String,
    always_on_top: bool,
    click_through: bool,
    x: Option<i32>,
    y: Option<i32>,
    #[serde(default)]
    autostart: bool,
}

impl Default for WidgetState {
    fn default() -> Self {
        Self {
            mode: "standard".to_string(),
            always_on_top: true,
            click_through: false,
            x: None,
            y: None,
            autostart: false,
        }
    }
}

struct AppState {
    widget: Mutex<WidgetState>,
    state_path: PathBuf,
}

fn load_state(path: &PathBuf) -> WidgetState {
    fs::read_to_string(path)
        .ok()
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or_default()
}

fn save_state(path: &PathBuf, state: &WidgetState) {
    if let Some(parent) = path.parent() {
        let _ = fs::create_dir_all(parent);
    }
    if let Ok(json) = serde_json::to_string_pretty(state) {
        let _ = fs::write(path, json);
    }
}

fn mode_dimensions(mode: &str) -> (f64, f64) {
    match mode {
        "pill" => (348.0, 68.0),
        "quote" => (368.0, 214.0),
        "expanded" => (368.0, 560.0),
        "settings" => (368.0, 480.0),
        _ => (356.0, 212.0), // standard card
    }
}

fn apply_mode(app: &AppHandle, mode: &str) {
    let (w, h) = mode_dimensions(mode);
    if let Some(win) = app.get_webview_window("main") {
        let _ = win.set_size(LogicalSize::new(w, h));
    }
    if let Some(state) = app.try_state::<AppState>() {
        if let Ok(mut ws) = state.widget.lock() {
            if mode != "settings" {
                ws.mode = mode.to_string();
                save_state(&state.state_path, &ws);
            }
        }
    }
    let _ = app.emit("widget-mode-changed", mode);
}

fn snap_to_corner(app: &AppHandle, corner: &str) {
    let Some(win) = app.get_webview_window("main") else { return };
    let Ok(Some(monitor)) = win.current_monitor() else { return };
    let mon_size = monitor.size();
    let scale = monitor.scale_factor();
    let mon_w = mon_size.width as f64 / scale;
    let mon_h = mon_size.height as f64 / scale;
    let win_size = win.outer_size().unwrap_or(tauri::PhysicalSize::new(356, 212));
    let w = win_size.width as f64 / scale;
    let h = win_size.height as f64 / scale;
    let margin = 20.0;
    let taskbar = 52.0;

    let (x, y) = match corner {
        "top-left" => (margin, margin),
        "top-right" => ((mon_w - w - margin).max(margin), margin),
        "bottom-left" => (margin, (mon_h - h - taskbar).max(margin)),
        _ => ((mon_w - w - margin).max(margin), (mon_h - h - taskbar).max(margin)),
    };

    let _ = win.set_position(LogicalPosition::new(x, y));
    if let Some(state) = app.try_state::<AppState>() {
        if let Ok(pos) = win.outer_position() {
            if let Ok(mut ws) = state.widget.lock() {
                ws.x = Some(pos.x);
                ws.y = Some(pos.y);
                save_state(&state.state_path, &ws);
            }
        }
    }
}

fn toggle_click_through(app: &AppHandle) -> bool {
    let mut new_val = false;
    if let Some(state) = app.try_state::<AppState>() {
        if let Ok(mut ws) = state.widget.lock() {
            ws.click_through = !ws.click_through;
            new_val = ws.click_through;
            save_state(&state.state_path, &ws);
        }
    }
    if let Some(win) = app.get_webview_window("main") {
        let _ = win.set_ignore_cursor_events(new_val);
    }
    let _ = app.emit("click-through-changed", new_val);
    new_val
}

fn set_on_top(app: &AppHandle, on_top: bool) {
    if let Some(win) = app.get_webview_window("main") {
        let _ = win.set_always_on_top(on_top);
    }
    if let Some(state) = app.try_state::<AppState>() {
        if let Ok(mut ws) = state.widget.lock() {
            ws.always_on_top = on_top;
            save_state(&state.state_path, &ws);
        }
    }
    let _ = app.emit("always-on-top-changed", on_top);
}

#[tauri::command]
fn get_widget_state(state: tauri::State<AppState>) -> WidgetState {
    state.widget.lock().map(|ws| ws.clone()).unwrap_or_default()
}

#[tauri::command]
fn set_widget_mode(app: AppHandle, mode: String) {
    apply_mode(&app, &mode);
}

#[tauri::command]
fn set_always_on_top_cmd(app: AppHandle, on_top: bool) {
    set_on_top(&app, on_top);
}

#[tauri::command]
fn toggle_click_through_cmd(app: AppHandle) -> bool {
    toggle_click_through(&app)
}

#[tauri::command]
fn set_autostart_cmd(app: AppHandle, enabled: bool) -> Result<bool, String> {
    let autolaunch = app.autolaunch();
    let res = if enabled {
        autolaunch.enable()
    } else {
        autolaunch.disable()
    };
    res.map_err(|e| e.to_string())?;
    if let Some(state) = app.try_state::<AppState>() {
        if let Ok(mut ws) = state.widget.lock() {
            ws.autostart = enabled;
            save_state(&state.state_path, &ws);
        }
    }
    Ok(enabled)
}

#[tauri::command]
fn snap_widget(app: AppHandle, corner: String) {
    snap_to_corner(&app, &corner);
}

#[tauri::command]
fn update_tray_tooltip(app: AppHandle, text: String) {
    if let Some(tray) = app.tray_by_id("main-tray") {
        let _ = tray.set_tooltip(Some(text));
    }
}

#[tauri::command]
fn send_prayer_notification(app: AppHandle, title: String, body: String) {
    let _ = app
        .notification()
        .builder()
        .title(&title)
        .body(&body)
        .show();
}

#[tauri::command]
fn hide_widget(app: AppHandle) {
    if let Some(win) = app.get_webview_window("main") {
        let _ = win.hide();
    }
}

#[tauri::command]
fn quit_app(app: AppHandle) {
    app.exit(0);
}

pub fn run() {
    let shortcut = Shortcut::new(Some(Modifiers::CONTROL | Modifiers::ALT), Code::KeyP);

    tauri::Builder::default()
        .plugin(tauri_plugin_notification::init())
        .plugin(tauri_plugin_autostart::init(
            MacosLauncher::LaunchAgent,
            Some(vec!["--minimized"]),
        ))
        .plugin(
            tauri_plugin_global_shortcut::Builder::new()
                .with_handler(move |app, sc, event| {
                    if sc == &shortcut && event.state() == ShortcutState::Pressed {
                        toggle_click_through(app);
                    }
                })
                .build(),
        )
        .setup(move |app| {
            let app_dir = app
                .path()
                .app_config_dir()
                .unwrap_or_else(|_| std::env::temp_dir());
            let state_path = app_dir.join("widget_state.json");
            let initial = load_state(&state_path);

            app.manage(AppState {
                widget: Mutex::new(initial.clone()),
                state_path: state_path.clone(),
            });

            // Register global lock/unlock hotkey (Ctrl+Alt+P)
            let _ = app.global_shortcut().register(shortcut);

            // Configure window initial state & position
            if let Some(win) = app.get_webview_window("main") {
                let (w, h) = mode_dimensions(&initial.mode);
                let _ = win.set_size(LogicalSize::new(w, h));
                let _ = win.set_always_on_top(initial.always_on_top);
                let _ = win.set_ignore_cursor_events(initial.click_through);

                if let (Some(x), Some(y)) = (initial.x, initial.y) {
                    let _ = win.set_position(PhysicalPosition::new(x, y));
                } else {
                    snap_to_corner(app.handle(), "top-right");
                }

                // Persist position when dragged
                let handle = app.handle().clone();
                win.on_window_event(move |event| {
                    if let tauri::WindowEvent::Moved(pos) = event {
                        if let Some(st) = handle.try_state::<AppState>() {
                            if let Ok(mut ws) = st.widget.lock() {
                                ws.x = Some(pos.x);
                                ws.y = Some(pos.y);
                                save_state(&st.state_path, &ws);
                            }
                        }
                    }
                });
            }

            // Build system tray menu
            let item_toggle = MenuItem::with_id(app, "toggle", "Show / Hide Widget", true, None::<&str>)?;
            let sep1 = PredefinedMenuItem::separator(app)?;
            let item_pill = MenuItem::with_id(app, "mode_pill", "Micro Pill Bar", true, None::<&str>)?;
            let item_std = MenuItem::with_id(app, "mode_standard", "Standard Card", true, None::<&str>)?;
            let item_quote = MenuItem::with_id(app, "mode_quote", "Daily Quote Card", true, None::<&str>)?;
            let item_exp = MenuItem::with_id(app, "mode_expanded", "Expanded Schedule", true, None::<&str>)?;
            let sep2 = PredefinedMenuItem::separator(app)?;
            let item_ontop = MenuItem::with_id(app, "toggle_ontop", "Toggle Always on Top", true, None::<&str>)?;
            let item_lock = MenuItem::with_id(
                app,
                "toggle_lock",
                "Lock / Unlock Click-Through (Ctrl+Alt+P)",
                true,
                None::<&str>,
            )?;
            let sep3 = PredefinedMenuItem::separator(app)?;
            let item_tr = MenuItem::with_id(app, "snap_tr", "Snap Top-Right", true, None::<&str>)?;
            let item_tl = MenuItem::with_id(app, "snap_tl", "Snap Top-Left", true, None::<&str>)?;
            let item_br = MenuItem::with_id(app, "snap_br", "Snap Bottom-Right", true, None::<&str>)?;
            let item_bl = MenuItem::with_id(app, "snap_bl", "Snap Bottom-Left", true, None::<&str>)?;
            let sep4 = PredefinedMenuItem::separator(app)?;
            let item_quit = MenuItem::with_id(app, "quit", "Quit Prayer Times", true, None::<&str>)?;

            let menu = Menu::with_items(
                app,
                &[
                    &item_toggle,
                    &sep1,
                    &item_pill,
                    &item_std,
                    &item_quote,
                    &item_exp,
                    &sep2,
                    &item_ontop,
                    &item_lock,
                    &sep3,
                    &item_tr,
                    &item_tl,
                    &item_br,
                    &item_bl,
                    &sep4,
                    &item_quit,
                ],
            )?;

            let mut tray_builder = TrayIconBuilder::with_id("main-tray")
                .menu(&menu)
                .tooltip("Prayer Times Widget")
                .show_menu_on_left_click(false)
                .on_menu_event(|app, event| match event.id.as_ref() {
                    "toggle" => {
                        if let Some(win) = app.get_webview_window("main") {
                            if win.is_visible().unwrap_or(false) {
                                let _ = win.hide();
                            } else {
                                let _ = win.show();
                                let _ = win.set_focus();
                            }
                        }
                    }
                    "mode_pill" => apply_mode(app, "pill"),
                    "mode_standard" => apply_mode(app, "standard"),
                    "mode_quote" => apply_mode(app, "quote"),
                    "mode_expanded" => apply_mode(app, "expanded"),
                    "toggle_ontop" => {
                        let next = app
                            .try_state::<AppState>()
                            .and_then(|s| s.widget.lock().ok().map(|ws| !ws.always_on_top))
                            .unwrap_or(true);
                        set_on_top(app, next);
                    }
                    "toggle_lock" => {
                        toggle_click_through(app);
                    }
                    "snap_tr" => snap_to_corner(app, "top-right"),
                    "snap_tl" => snap_to_corner(app, "top-left"),
                    "snap_br" => snap_to_corner(app, "bottom-right"),
                    "snap_bl" => snap_to_corner(app, "bottom-left"),
                    "quit" => app.exit(0),
                    _ => {}
                })
                .on_tray_icon_event(|tray, event| {
                    if let TrayIconEvent::Click {
                        button: MouseButton::Left,
                        button_state: MouseButtonState::Up,
                        ..
                    } = event
                    {
                        let app = tray.app_handle();
                        if let Some(win) = app.get_webview_window("main") {
                            if win.is_visible().unwrap_or(false) {
                                let _ = win.hide();
                            } else {
                                let _ = win.show();
                                let _ = win.set_focus();
                            }
                        }
                    }
                });

            if let Some(icon) = app.default_window_icon().cloned() {
                tray_builder = tray_builder.icon(icon);
            }
            tray_builder.build(app)?;

            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            get_widget_state,
            set_widget_mode,
            set_always_on_top_cmd,
            toggle_click_through_cmd,
            set_autostart_cmd,
            snap_widget,
            update_tray_tooltip,
            send_prayer_notification,
            hide_widget,
            quit_app
        ])
        .run(tauri::generate_context!())
        .expect("error while running Prayer Times desktop widget");
}
