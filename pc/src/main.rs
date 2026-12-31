//! Wax for the PC: a window around the page in web/, and the part of the Spotify login that a page cannot do by itself.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use std::{
    io::{BufRead, BufReader, Write},
    net::TcpListener,
    sync::atomic::{AtomicBool, AtomicU32, Ordering},
    time::{Duration, Instant},
};
use tauri::{
    image::Image,
    include_image,
    menu::{Menu, MenuItem},
    tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent},
    AppHandle, Emitter, Manager, WebviewWindow, WindowEvent,
};

const LOGIN: &str = "https://accounts.spotify.com/authorize?";
const WAIT: Duration = Duration::from_secs(180);
const DONE: &str = "<!doctype html><meta charset=utf-8><title>Wax</title><style>body{background:#0b0705;color:#f3e7d3;font:600 28px/1.4 system-ui;display:grid;place-content:center;height:90vh;text-align:center}</style>Fatto. Puoi chiudere questa pagina e tornare a Wax.<br>Done. You can close this page and go back to Wax.";

static TURN: AtomicU32 = AtomicU32::new(0);

/// Opens Spotify's own page in the browser of the user and waits for its answer on 127.0.0.1:8888.
/// Returns what comes after the question mark. A new login takes the place of one left halfway.
#[tauri::command(async)]
fn spotify_login(window: WebviewWindow, url: String) -> Result<String, String> {
    if !url.starts_with(LOGIN) {
        return Err("url".into());
    }
    let turn = TURN.fetch_add(1, Ordering::SeqCst) + 1;
    let start = Instant::now();
    let listener = loop {
        match TcpListener::bind(("127.0.0.1", 8888)) {
            Ok(l) => break l,
            Err(_) if start.elapsed() < Duration::from_secs(1) => std::thread::sleep(Duration::from_millis(100)),       // the one before is letting go
            Err(_) => return Err("busy".into()),
        }
    };
    listener.set_nonblocking(true).map_err(|e| e.to_string())?;
    open::that_detached(&url).map_err(|e| e.to_string())?;
    while start.elapsed() < WAIT && TURN.load(Ordering::SeqCst) == turn {
        let Ok((mut c, _)) = listener.accept() else {
            std::thread::sleep(Duration::from_millis(60));
            continue;
        };
        let _ = c.set_nonblocking(false);
        let _ = c.set_read_timeout(Some(Duration::from_secs(2)));
        let mut line = String::new();
        if BufReader::new(std::io::Read::take(&c, 8192)).read_line(&mut line).is_err() {
            continue;
        }
        let answer = line.split(' ').nth(1).and_then(|p| p.strip_prefix("/callback?")).map(str::to_owned);
        let (status, body) = if answer.is_some() { ("200 OK", DONE) } else { ("404 Not Found", "") };
        let _ = write!(c, "HTTP/1.1 {status}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}", body.len());
        if let Some(q) = answer {
            show(window.app_handle());
            return Ok(q);
        }
    }
    Err("time".into())
}

/// Where the user finds the Client ID.
#[tauri::command]
fn spotify_dashboard() {
    let _ = open::that_detached("https://developer.spotify.com/dashboard");
}

// ---------- only an icon next to the clock, for those who choose it ----------

static TRAY: AtomicBool = AtomicBool::new(false);
const ICONS: [(f64, Image<'_>); 7] = [
    (16., include_image!("icons/tray-16.png")),
    (20., include_image!("icons/tray-20.png")),
    (24., include_image!("icons/tray-24.png")),
    (28., include_image!("icons/tray-28.png")),
    (32., include_image!("icons/tray-32.png")),
    (40., include_image!("icons/tray-40.png")),
    (48., include_image!("icons/tray-48.png")),
];

/// The page stops drawing while nobody can see it.
fn away(app: &AppHandle, on: bool) {
    let _ = app.emit("away", on);
}

fn show(app: &AppHandle) {
    if let Some(w) = app.get_webview_window("main") {
        let _ = w.unminimize();                 // first: shown while minimised, it would hide again
        let _ = w.show();
        let _ = w.set_focus();
        away(app, false);
    }
}

fn hide(app: &AppHandle) {
    if let Some(w) = app.get_webview_window("main") {
        let _ = w.hide();
        away(app, true);
    }
}

/// On: no button on the taskbar, an icon next to the clock instead; closing or minimising the window only hides it. Words: open, pause, quit.
#[tauri::command]
fn tray(app: AppHandle, window: WebviewWindow, on: bool, words: [String; 3]) -> Result<(), String> {
    let e = |e: tauri::Error| e.to_string();
    TRAY.store(on, Ordering::SeqCst);
    app.remove_tray_by_id("wax");
    if on {
        let item = |id: &str, text: &str| MenuItem::with_id(&app, id, text, true, None::<&str>);
        let menu = Menu::with_items(&app, &[&item("open", &words[0]).map_err(e)?, &item("pause", &words[1]).map_err(e)?, &item("quit", &words[2]).map_err(e)?]).map_err(e)?;
        let size = 16. * window.scale_factor().map_err(e)?;
        let icon = ICONS.iter().find(|(n, _)| *n >= size - 0.5).unwrap_or(&ICONS[6]).1.clone();
        TrayIconBuilder::with_id("wax")
            .icon(icon)
            .tooltip("Wax")
            .menu(&menu)
            .show_menu_on_left_click(false)
            .on_menu_event(|app, event| match event.id().as_ref() {
                "open" => show(app),
                "pause" => drop(app.emit("pause", ())),
                "quit" => app.exit(0),
                _ => {}
            })
            .on_tray_icon_event(|icon, event| {
                if let TrayIconEvent::Click { button: MouseButton::Left, button_state: MouseButtonState::Up, .. } = event {
                    let app = icon.app_handle();
                    let visible = app.get_webview_window("main").is_some_and(|w| w.is_visible().unwrap_or(false));
                    if visible { hide(app) } else { show(app) }
                }
            })
            .build(&app)
            .map_err(e)?;
    }
    window.set_skip_taskbar(on).map_err(e)
}

fn main() {
    tauri::Builder::default()
        // opened a second time, it brings back the window that may be hidden
        .plugin(tauri_plugin_single_instance::init(|app, _, _| show(app)))
        .invoke_handler(tauri::generate_handler![spotify_login, spotify_dashboard, tray])
        .on_window_event(|window, event| {
            if !TRAY.load(Ordering::SeqCst) {
                return;
            }
            match event {
                WindowEvent::CloseRequested { api, .. } => {
                    api.prevent_close();
                    hide(window.app_handle());
                }
                WindowEvent::Resized(_) if window.is_minimized().unwrap_or(false) => hide(window.app_handle()),
                _ => {}
            }
        })
        .setup(|app| {
            if let Some(w) = app.get_webview_window("main") {
                let _ = w.set_focus();
            }
            Ok(())
        })
        .run(tauri::generate_context!())
        .expect("Wax could not start");
}
