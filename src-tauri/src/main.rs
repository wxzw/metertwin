#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use std::net::TcpListener;
use std::path::PathBuf;
use std::process::{Child, Command};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};
use tauri::menu::{Menu, MenuItem};
use tauri::tray::TrayIconBuilder;
use tauri::{Manager, WindowEvent};

#[cfg(target_os = "windows")]
use std::os::windows::process::CommandExt;

#[cfg(target_os = "windows")]
const CREATE_NO_WINDOW: u32 = 0x0800_0000;

struct SidecarState {
    port: u16,
    child: Arc<Mutex<Option<Child>>>,
}

fn find_free_port(preferred: u16) -> u16 {
    if TcpListener::bind(("127.0.0.1", preferred)).is_ok() {
        return preferred;
    }
    TcpListener::bind(("127.0.0.1", 0))
        .and_then(|l| l.local_addr())
        .map(|a| a.port())
        .unwrap_or(preferred)
}

fn spawn_backend(port: u16, resource_dir: PathBuf, data_dir: PathBuf) -> Option<Child> {
    let java_bin = if cfg!(target_os = "windows") {
        let embedded = resource_dir.join("resources").join("jre").join("bin").join("java.exe");
        if embedded.exists() { embedded } else { PathBuf::from("java") }
    } else {
        let embedded = resource_dir.join("resources").join("jre").join("bin").join("java");
        if embedded.exists() { embedded } else { PathBuf::from("java") }
    };
    let jar_path = resource_dir.join("resources").join("metertwin-core.jar");
    if !jar_path.exists() {
        return None;
    }

    let mut cmd = Command::new(java_bin);
    cmd.arg("-jar")
        .arg(jar_path)
        .arg(format!("--server.port={port}"))
        .arg("--server.address=127.0.0.1")
        .arg(format!("--metertwin.data-dir={}", data_dir.to_string_lossy()));

    #[cfg(target_os = "windows")]
    cmd.creation_flags(CREATE_NO_WINDOW);

    cmd.spawn().ok()
}

fn wait_for_health(port: u16, timeout: Duration) {
    let url = format!("http://127.0.0.1:{port}/api/system/health");
    let client = reqwest::blocking::Client::builder()
        .timeout(Duration::from_millis(400))
        .build()
        .ok();
    let deadline = Instant::now() + timeout;
    while Instant::now() < deadline {
        if let Some(ref c) = client {
            if let Ok(resp) = c.get(&url).send() {
                if resp.status().is_success() {
                    return;
                }
            }
        }
        thread::sleep(Duration::from_millis(180));
    }
}

fn shutdown_backend(port: u16, child_lock: &Arc<Mutex<Option<Child>>>) {
    if let Ok(client) = reqwest::blocking::Client::builder()
        .timeout(Duration::from_millis(800))
        .build()
    {
        let _ = client
            .post(format!("http://127.0.0.1:{port}/api/system/shutdown"))
            .send();
    }
    thread::sleep(Duration::from_millis(450));
    if let Ok(mut guard) = child_lock.lock() {
        if let Some(mut child) = guard.take() {
            let _ = child.kill();
            let _ = child.wait();
        }
    }
}

#[tauri::command]
fn prepare_for_update(state: tauri::State<'_, SidecarState>) {
    shutdown_backend(state.port, &state.child);
}

fn main() {
    let port = find_free_port(18090);
    let child_arc: Arc<Mutex<Option<Child>>> = Arc::new(Mutex::new(None));

    tauri::Builder::default()
        .plugin(tauri_plugin_updater::Builder::new().build())
        .plugin(tauri_plugin_process::init())
        .manage(SidecarState {
            port,
            child: child_arc.clone(),
        })
        .invoke_handler(tauri::generate_handler![prepare_for_update])
        .setup(move |app| {
            let res_dir = app.path().resource_dir().unwrap_or_else(|_| PathBuf::from("."));
            let data_dir = app
                .path()
                .app_data_dir()
                .unwrap_or_else(|_| PathBuf::from("./data"))
                .join("data");
            let _ = std::fs::create_dir_all(&data_dir);

            if let Some(child) = spawn_backend(port, res_dir, data_dir) {
                if let Ok(mut guard) = child_arc.lock() {
                    *guard = Some(child);
                }
                wait_for_health(port, Duration::from_secs(15));
            }

            let show_item = MenuItem::with_id(app, "show", "Open MeterTwin", true, None::<&str>)?;
            let offline_item = MenuItem::with_id(app, "offline", "Offline All Meters", true, None::<&str>)?;
            let quit_item = MenuItem::with_id(app, "quit", "Quit MeterTwin", true, None::<&str>)?;
            let menu = Menu::with_items(app, &[&show_item, &offline_item, &quit_item])?;

            let tray_child = child_arc.clone();
            let mut tray_builder = TrayIconBuilder::new()
                .tooltip("MeterTwin — AMI Digital Twin Workbench")
                .menu(&menu);
            if let Some(icon) = app.default_window_icon() {
                tray_builder = tray_builder.icon(icon.clone());
            }
            tray_builder
                .on_menu_event(move |app, event| match event.id.as_ref() {
                    "show" => {
                        if let Some(win) = app.get_webview_window("main") {
                            let _ = win.show();
                            let _ = win.set_focus();
                        }
                    }
                    "offline" => {
                        let _ = reqwest::blocking::Client::new()
                            .post(format!("http://127.0.0.1:{port}/api/meters/offline-all"))
                            .send();
                    }
                    "quit" => {
                        shutdown_backend(port, &tray_child);
                        app.exit(0);
                    }
                    _ => {}
                })
                .build(app)?;

            Ok(())
        })
        .on_window_event(|window, event| {
            if let WindowEvent::CloseRequested { api, .. } = event {
                api.prevent_close();
                let _ = window.hide();
            }
        })
        .run(tauri::generate_context!())
        .expect("error while running MeterTwin desktop shell");
}
