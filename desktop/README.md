# Prayer Times Desktop Widget (Rust + Tauri v2)

A lightweight, frameless, **no-map** desktop prayer widget built with **Rust** and **Tauri v2**.

## Features
- **3 Switchable Widget Modes**: Micro Pill Bar (`340×66`), Standard Card (`356×212`), and Expanded Schedule (`368×440`).
- **4 Themes + Opacity Slider**: Dark Emerald, Warm Cream, Light, and Frosted Glass (`35%–100%`).
- **System Tray Integration**: Live countdown tooltip, left-click show/hide, corner snapping, mode switching, and lock toggle.
- **Click-Through Lock Mode**: Press **`Ctrl+Alt+P`** (or use the tray menu) so mouse clicks pass straight through the widget.
- **Offline-First**: Built-in astronomical solar engine + automatic monthly UmmahAPI sync when online.
- **Native Alerts & Autostart**: 15-minute before/after desktop notifications and optional start with Windows.
- **Zero Map Bloat**: No Leaflet or GIS dataset bundled — fast startup and minimal RAM.

## Build & Run (Windows)
1. Install Rust via `winget install Rustlang.Rustup` (restart your terminal after installing).
2. Ensure Visual Studio C++ Build Tools (Desktop development with C++) are installed.
3. Install the Tauri CLI:
   ```powershell
   cargo install tauri-cli --version "^2" --locked
   ```
4. From `desktop/`:
   ```powershell
   cargo tauri dev     # live development window
   cargo tauri build   # produces Windows .msi / .exe installer
   ```
