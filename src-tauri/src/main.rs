#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use std::fs::OpenOptions;
use std::net::TcpListener;
use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::Duration;
use tauri::menu::{Menu, MenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{Manager, RunEvent, WindowEvent};

#[cfg(target_os = "windows")]
use std::os::windows::process::CommandExt;

#[cfg(target_os = "windows")]
const CREATE_NO_WINDOW: u32 = 0x0800_0000;

struct SidecarState {
    port: u16,
    child: Arc<Mutex<Option<Child>>>,
}

/// Strip Windows extended-length path prefix (`\\?\`) so `java.exe -jar` accepts the path.
fn clean_path(p: &Path) -> PathBuf {
    let s = p.to_string_lossy();
    if let Some(stripped) = s.strip_prefix(r"\\?\") {
        PathBuf::from(stripped)
    } else {
        p.to_path_buf()
    }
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
    let res = clean_path(&resource_dir);
    let data = clean_path(&data_dir);

    let java_bin = if cfg!(target_os = "windows") {
        let embedded = res.join("resources").join("jre").join("bin").join("java.exe");
        if embedded.exists() {
            embedded
        } else {
            PathBuf::from("java")
        }
    } else {
        let embedded = res.join("resources").join("jre").join("bin").join("java");
        if embedded.exists() {
            embedded
        } else {
            PathBuf::from("java")
        }
    };

    let jar_path = res.join("resources").join("metertwin-core.jar");
    if !jar_path.exists() {
        return None;
    }

    let log_path = data.join("backend.log");
    let stdout_cfg = OpenOptions::new()
        .create(true)
        .write(true)
        .truncate(true)
        .open(&log_path)
        .map(Stdio::from)
        .unwrap_or_else(|_| Stdio::null());
    let stderr_cfg = OpenOptions::new()
        .create(true)
        .append(true)
        .open(&log_path)
        .map(Stdio::from)
        .unwrap_or_else(|_| Stdio::null());

    let mut cmd = Command::new(java_bin);
    cmd.arg("-Xms128m")
        .arg("-Xmx512m")
        .arg("-jar")
        .arg(jar_path)
        .arg(format!("--server.port={port}"))
        .arg("--server.address=127.0.0.1")
        .arg(format!("--metertwin.data-dir={}", data.to_string_lossy()))
        .stdin(Stdio::null())
        .stdout(stdout_cfg)
        .stderr(stderr_cfg);

    #[cfg(target_os = "windows")]
    cmd.creation_flags(CREATE_NO_WINDOW);

    cmd.spawn().ok()
}

fn shutdown_backend(port: u16, child_lock: &Arc<Mutex<Option<Child>>>) {
    if let Ok(client) = reqwest::blocking::Client::builder()
        .timeout(Duration::from_millis(600))
        .build()
    {
        let _ = client
            .post(format!("http://127.0.0.1:{port}/api/system/shutdown"))
            .send();
    }
    thread::sleep(Duration::from_millis(250));
    if let Ok(mut guard) = child_lock.lock() {
        if let Some(mut child) = guard.take() {
            let _ = child.kill();
            let _ = child.wait();
        }
    }
}

#[tauri::command]
fn get_backend_port(state: tauri::State<'_, SidecarState>) -> u16 {
    state.port
}

#[tauri::command]
fn prepare_for_update(state: tauri::State<'_, SidecarState>) {
    shutdown_backend(state.port, &state.child);
}

fn main() {
    let port = find_free_port(18090);
    let child_arc: Arc<Mutex<Option<Child>>> = Arc::new(Mutex::new(None));
    let exit_child = child_arc.clone();

    let app = tauri::Builder::default()
        .plugin(tauri_plugin_updater::Builder::new().build())
        .plugin(tauri_plugin_process::init())
        .manage(SidecarState {
            port,
            child: child_arc.clone(),
        })
        .invoke_handler(tauri::generate_handler![get_backend_port, prepare_for_update])
        .setup(move |app| {
            let res_dir = app.path().resource_dir().unwrap_or_else(|_| PathBuf::from("."));
            let data_dir = app
                .path()
                .app_data_dir()
                .unwrap_or_else(|_| PathBuf::from("./data"))
                .join("data");
            let _ = std::fs::create_dir_all(&data_dir);

            // Spawn embedded Java backend asynchronously so the desktop window opens instantaneously
            let spawn_child = child_arc.clone();
            thread::spawn(move || {
                if let Some(child) = spawn_backend(port, res_dir, data_dir) {
                    if let Ok(mut guard) = spawn_child.lock() {
                        *guard = Some(child);
                    }
                }
            });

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
                .on_tray_icon_event(|tray, event| {
                    if let TrayIconEvent::Click {
                        button: MouseButton::Left,
                        button_state: MouseButtonState::Up,
                        ..
                    } = event
                    {
                        if let Some(win) = tray.app_handle().get_webview_window("main") {
                            let _ = win.unminimize();
                            let _ = win.show();
                            let _ = win.set_focus();
                        }
                    }
                })
                .on_menu_event(move |app, event| match event.id.as_ref() {
                    "show" => {
                        if let Some(win) = app.get_webview_window("main") {
                            let _ = win.unminimize();
                            let _ = win.show();
                            let _ = win.set_focus();
                        }
                    }
                    "offline" => {
                        thread::spawn(move || {
                            let _ = reqwest::blocking::Client::new()
                                .post(format!("http://127.0.0.1:{port}/api/meters/offline-all"))
                                .send();
                        });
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
        .on_window_event(|_window, event| {
            if let WindowEvent::CloseRequested { .. } = event {
                // Allow clean app exit so no zombie Java backend remains
            }
        })
        .build(tauri::generate_context!())
        .expect("error while building MeterTwin desktop shell");

    app.run(move |_app_handle, event| {
        if let RunEvent::Exit = event {
            shutdown_backend(port, &exit_child);
        }
    });
}
