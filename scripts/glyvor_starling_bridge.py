#!/usr/bin/env python3
"""Pinned integration layer between Glyvor Java account selection and Starling's native engine."""
from pathlib import Path


def once(text: str, old: str, new: str, label: str) -> str:
    count = text.count(old)
    if count != 1:
        raise RuntimeError(f"{label}: expected one source match, found {count}")
    return text.replace(old, new, 1)


def patch_rust(source: Path) -> None:
    accounts_path = source / "crates/sunrise-client/src/accounts.rs"
    accounts = accounts_path.read_text(encoding="utf-8")
    # The build script may be run repeatedly in the same worktree. A complete
    # successful bridge patch is kept in place rather than applied twice.
    if "pub fn queue_external_account(" in accounts:
        return
    marker = "/// Where the game's account is: what the account screen shows."
    bridge = r'''
#[derive(Clone)]
struct ExternalAccount {
    provider: String,
    name: String,
    uuid: String,
    access_token: String,
    xuid: Option<String>,
}
static EXTERNAL_PENDING: OnceLock<Mutex<Option<ExternalAccount>>> = OnceLock::new();
static EXTERNAL_ACTIVE: AtomicBool = AtomicBool::new(false);

/// Queue the selected Java account. The access token is held in memory only.
pub fn queue_external_account(
    provider: String, name: String, uuid: String, access_token: String, xuid: Option<String>,
) -> Result<(), String> {
    let name = name.trim().to_owned();
    if name.is_empty() || name.chars().count() > 16 {
        return Err("The selected Minecraft account has an invalid player name.".into());
    }
    match provider.as_str() {
        "local" => {
            if !starling_account::OFFLINE || !starling_account::valid_offline_name(&name) {
                return Err("This build cannot use the selected offline account.".into());
            }
        }
        "microsoft" | "elyby" => {
            if crate::auth::parse_uuid(&uuid).is_none() || access_token.is_empty() {
                return Err("The selected online account has an invalid session.".into());
            }
        }
        _ => return Err("The selected account provider is unsupported.".into()),
    }
    *EXTERNAL_PENDING.get_or_init(|| Mutex::new(None))
        .lock().unwrap_or_else(PoisonError::into_inner) =
        Some(ExternalAccount { provider, name, uuid, access_token, xuid });
    Ok(())
}

/// Import Java metadata into Starling and install an in-memory Minecraft session.
pub fn apply_external_account() -> Result<bool, String> {
    let pending = EXTERNAL_PENDING.get_or_init(|| Mutex::new(None))
        .lock().unwrap_or_else(PoisonError::into_inner).clone();
    let Some(external) = pending else { return Ok(false); };
    let mut profiles = starling_account::Accounts::load(&dir());

    let (next_state, next_session) = if external.provider == "local" {
        if !starling_account::OFFLINE
            || !starling_account::valid_offline_name(&external.name)
        {
            return Err("The selected offline account is not supported by this build.".into());
        }
        profiles.offline.retain(|name| name != &external.name);
        profiles.offline.push(external.name.clone());
        profiles.selected = None;
        profiles.offline_selected = Some(external.name.clone());
        (State::OfflineProfile(external.name), None)
    } else {
        let provider = match external.provider.as_str() {
            "microsoft" => Provider::Microsoft,
            "elyby" => Provider::Ely,
            _ => return Err("The selected account provider is unsupported.".into()),
        };
        let uuid = crate::auth::parse_uuid(&external.uuid)
            .ok_or("The selected Minecraft account has an invalid UUID.")?;
        let account = Account {
            provider, uuid: format!("{uuid:032x}"), name: external.name.clone(),
            skin: None, cape: None,
        };
        let key = account.key();
        profiles.accounts.retain(|saved| saved.key() != key);
        profiles.accounts.push(account.clone());
        profiles.selected = Some(key);
        profiles.offline_selected = None;
        let mut session = match provider {
            Provider::Microsoft => crate::auth::AuthSession::new(
                &external.name, uuid, &external.access_token,
            ),
            Provider::Ely => crate::auth::AuthSession::ely(
                &external.name, uuid, &external.access_token,
            ),
        };
        session.xuid = external.xuid.clone();
        (State::SignedIn(account), Some(session))
    };

    profiles.save(&dir())?;
    match next_session {
        Some(session) => crate::auth::set_current(session),
        None => crate::auth::clear_current(),
    }
    {
        let mut current = shared();
        current.profiles = Some(profiles);
        current.state = next_state;
    }
    *EXTERNAL_PENDING.get_or_init(|| Mutex::new(None))
        .lock().unwrap_or_else(PoisonError::into_inner) = None;
    EXTERNAL_ACTIVE.store(true, Ordering::Release);
    Ok(true)
}

'''
    accounts = once(accounts, marker, bridge + marker, "Java account bridge")
    accounts = once(
        accounts,
        "pub fn resume() {\n    if profiles().player().is_none() {",
        "pub fn resume() {\n    if EXTERNAL_ACTIVE.load(Ordering::Acquire) {\n        return;\n    }\n    if profiles().player().is_none() {",
        "Java account renewal guard",
    )
    accounts_path.write_text(accounts, encoding="utf-8")

    android_path = source / "crates/sunrise-client/src/android.rs"
    android = android_path.read_text(encoding="utf-8")
    android = once(
        android,
        """    let private: PathBuf = app
        .internal_data_path()
        .unwrap_or_else(|| PathBuf::from("/data/local/tmp/sunrise"));""",
        """    let private: PathBuf = std::env::var_os("GLYVOR_STARLING_PRIVATE")
        .map(PathBuf::from)
        .or_else(|| app.internal_data_path())
        .unwrap_or_else(|| PathBuf::from("/data/local/tmp/sunrise"));""",
        "Use the Java-selected private directory for this instance",
    )
    marker = "pub fn apply_display_settings(settings: &sunrise_client::settings::Settings) {"
    helpers = r'''
static STARTUP_DECISION: std::sync::atomic::AtomicU8 =
    std::sync::atomic::AtomicU8::new(0);
pub fn retry_startup() {
    STARTUP_DECISION.store(1, std::sync::atomic::Ordering::Release);
}
pub fn exit_startup() {
    STARTUP_DECISION.store(2, std::sync::atomic::Ordering::Release);
}
fn startup_status(message: &str, percent: i32) {
    let _ = with_activity(|env, activity| {
        let message = env.new_string(message)?;
        env.call_method(activity, "startupStatus", "(Ljava/lang/String;I)V", &[
            jni::objects::JValue::Object(&message),
            jni::objects::JValue::Int(percent),
        ]).map(drop)
    });
}
fn ask_startup_retry(error: &str) -> bool {
    STARTUP_DECISION.store(0, std::sync::atomic::Ordering::Release);
    let shown = with_activity(|env, activity| {
        let message = env.new_string(error)?;
        env.call_method(activity, "startupError", "(Ljava/lang/String;)V", &[
            jni::objects::JValue::Object(&message),
        ]).map(drop).map(|_| true)
    }).unwrap_or(false);
    if !shown { return false; }
    loop {
        match STARTUP_DECISION.load(std::sync::atomic::Ordering::Acquire) {
            1 => return true,
            2 => return false,
            _ => std::thread::sleep(std::time::Duration::from_millis(150)),
        }
    }
}

/// Use Starling's hash-verifying downloader and resource preparer without its launcher UI.
fn prepare_external_game(private: &Path) -> Result<(), String> {
    let resources = private.join("resources");
    let _ = crate::preparer::set_aside_stale(&resources);
    if !matches!(crate::accounts::files(), crate::accounts::Files::Ready) {
        startup_status("Checking and downloading Minecraft files", -1);
        crate::accounts::download_files();
        loop {
            match crate::accounts::files() {
                crate::accounts::Files::Ready => break,
                crate::accounts::Files::Failed(error) => return Err(error),
                crate::accounts::Files::Checking => {
                    startup_status("Checking existing game files", -1);
                }
                crate::accounts::Files::Downloading(progress) => {
                    let percent = if progress.bytes_total == 0 { 0 } else {
                        (progress.bytes.saturating_mul(100) / progress.bytes_total).min(100) as i32
                    };
                    startup_status(&format!("Downloading and verifying files ({}/{})",
                        progress.files, progress.files_total), percent);
                }
                crate::accounts::Files::Missing => {
                    return Err("The Minecraft download did not start. Please retry.".into());
                }
            }
            std::thread::sleep(std::time::Duration::from_millis(250));
        }
    }
    let manifest = resources.join("sunrise-resources.json");
    let sounds = resources.join("assets/minecraft/sounds.json");
    if !(manifest.is_file() && sounds.is_file()) {
        startup_status("Preparing Java runtime and Minecraft resources", -1);
        crate::preparer::start(resources.clone());
        loop {
            match crate::preparer::stage() {
                crate::preparer::Stage::Java(done, total, _) => {
                    let percent = if total == 0 { 0 } else {
                        (done.saturating_mul(100) / total).min(100) as i32
                    };
                    startup_status("Installing Java runtime", percent);
                }
                crate::preparer::Stage::Unpacking => {
                    startup_status("Unpacking Java runtime", -1);
                }
                crate::preparer::Stage::Preparing(line) => {
                    startup_status(&format!("Preparing resources: {line}"), -1);
                }
                crate::preparer::Stage::Done => {
                    crate::preparer::clear();
                    break;
                }
                crate::preparer::Stage::Failed(error) => return Err(error),
                crate::preparer::Stage::Idle => {
                    return Err("Game preparation stopped before it completed.".into());
                }
            }
            std::thread::sleep(std::time::Duration::from_millis(250));
        }
    }
    crate::preparer::complete_sounds(&resources);
    if !manifest.is_file() || !sounds.is_file() {
        return Err("Game resources are incomplete after preparation.".into());
    }
    Ok(())
}

'''
    android = once(android, marker, helpers + marker, "Native startup helper")
    android = once(
        android,
        "    let _ = std::fs::create_dir_all(&private);\n    let mut notes = Vec::new();\n    let folder = game_folder(&private, &mut notes);",
        """    let _ = APP.set(app.clone());
    let _ = std::fs::create_dir_all(&private);
    unsafe {
        std::env::set_var("SUNRISE_PRIVATE", &private);
    }
    let external_account = loop {
        match crate::accounts::apply_external_account() {
            Ok(active) => break active,
            Err(error) => {
                if !ask_startup_retry(&error) {
                    finish_and_exit();
                }
            }
        }
    };
    let mut notes = Vec::new();
    let folder = game_folder(&private, &mut notes);""",
        "Import Java account before Starling owner gate",
    )
    android = once(
        android,
        "    let _ = APP.set(app);\n    // Starling: before the settings or the launcher read their start markers.",
        "    // APP is registered before importing the Java account.\n    // Starling: before the settings or the launcher read their start markers.",
        "Register Android activity before setup",
    )
    android = once(
        android,
        """    if let Err(error) = (hooks.platform)() {
        panic!("Sunrise: {error}");
    }
    crate::preparer::remove_wasm_std();""",
        """    if let Err(error) = (hooks.platform)() {
        panic!("Sunrise: {error}");
    }
    if in_game && external_account {
        loop {
            match prepare_external_game(&private) {
                Ok(()) => break,
                Err(error) => {
                    if !ask_startup_retry(&error) {
                        finish_and_exit();
                    }
                }
            }
        }
    }
    crate::preparer::remove_wasm_std();""",
        "Prepare files before Java-selected game starts",
    )
    android = once(
        android,
        "    (hooks.set_after_log)(Box::new(move || {",
        "    let private_for_log = private.clone();\n    (hooks.set_after_log)(Box::new(move || {",
        "Keep private path available for startup preparation",
    )
    android = once(
        android,
        '            home.display(),\n            private.display()\n',
        '            home.display(),\n            private_for_log.display()\n',
        "Avoid moving private path into the log closure",
    )
    android_path.write_text(android, encoding="utf-8")

    # Install a panic hook before NativeActivity starts its Rust event loop.
    # It writes directly to logcat because the file logger is not ready yet.
    lib_path = source / "crates/sunrise-client/src/android_lib.rs"
    lib = lib_path.read_text(encoding="utf-8")
    panic_hook = r'''/// Install a direct Android logcat panic hook before any Starling startup work.
fn install_startup_panic_hook() {
    std::panic::set_hook(Box::new(|info| {
        let mut message = format!("Glyvor/Starling Rust panic: {info}");
        if let Some(location) = info.location() {
            message.push_str(&format!(" at {}:{}:{}", location.file(), location.line(), location.column()));
        }
        sunrise_client::android::warn(&message);
    }));
}

'''
    if "fn install_startup_panic_hook()" not in lib:
        lib = once(
            lib,
            "/// NativeActivity's entry point (the manifest's `android.app.func_name`):",
            panic_hook + "/// NativeActivity's entry point (the manifest's `android.app.func_name`):",
            "Early Rust panic hook",
        )
    if "    install_startup_panic_hook();" not in lib:
        lib = once(
            lib,
            "    // SAFETY: NativeActivity's own arguments, passed on.\n    unsafe { sunrise_client::android::on_create(activity, saved, saved_size) }",
            "    install_startup_panic_hook();\n    // SAFETY: NativeActivity's own arguments, passed on.\n    unsafe { sunrise_client::android::on_create(activity, saved, saved_size) }",
            "Install panic hook before NativeActivity startup",
        )
    lib_path.write_text(lib, encoding="utf-8")

    lib = lib_path.read_text(encoding="utf-8")
    target = "/// `StarlingActivity.nativeDocumentResult`: the launcher's file picker answered (request 4101)."
    index = lib.find(target)
    if index < 0:
        raise RuntimeError("JNI bridge: nativeDocumentResult export not found")
    jni_bridge = r'''
/// Glyvor's Java-selected account. Credentials enter native memory only, never a file or log.
#[unsafe(no_mangle)]
extern "system" fn Java_io_github_juanluci_starling_StarlingActivity_onAccount(
    mut env: jni::JNIEnv, _class: jni::objects::JClass,
    provider: jni::objects::JString, name: jni::objects::JString,
    uuid: jni::objects::JString, access_token: jni::objects::JString,
    xuid: jni::objects::JString,
) {
    let read = |env: &mut jni::JNIEnv, value: jni::objects::JString| -> Option<String> {
        if value.is_null() { return None; }
        env.get_string(&value).ok().map(String::from)
    };
    let Some(provider) = read(&mut env, provider) else { return; };
    let Some(name) = read(&mut env, name) else { return; };
    let uuid = read(&mut env, uuid).unwrap_or_default();
    let token = read(&mut env, access_token).unwrap_or_default();
    let xuid = read(&mut env, xuid).filter(|value| !value.is_empty());
    if let Err(error) = sunrise_client::accounts::queue_external_account(
        provider, name, uuid, token, xuid,
    ) {
        sunrise_client::android::warn(&format!("Glyvor account hand-off was rejected: {error}"));
    }
}
#[unsafe(no_mangle)]
extern "system" fn Java_io_github_juanluci_starling_StarlingActivity_retryStartup(
    _env: jni::JNIEnv, _class: jni::objects::JClass,
) {
    sunrise_client::android::retry_startup();
}
#[unsafe(no_mangle)]
extern "system" fn Java_io_github_juanluci_starling_StarlingActivity_exitStartup(
    _env: jni::JNIEnv, _class: jni::objects::JClass,
) {
    sunrise_client::android::exit_startup();
}

'''
    lib = lib[:index] + jni_bridge + lib[index:]
    lib_path.write_text(lib, encoding="utf-8")


def patch_activity(java: Path) -> None:
    path = java / "StarlingActivity.java"
    text = path.read_text(encoding="utf-8")
    # The native library is loaded before this Activity imports the Java-selected account.
    text = once(text,
        "import git.artdeell.mojo.R;\n",
        """import git.artdeell.mojo.R;
import git.artdeell.mojo.authenticator.AuthType;
import git.artdeell.mojo.authenticator.accounts.Account;
import git.artdeell.mojo.authenticator.accounts.Accounts;
""",
        "StarlingActivity Java account imports")

    text = once(text,
        "    private static native void onStorage(String folder);",
        """    private static native void onStorage(String folder);
    private static native void onAccount(String provider, String name, String uuid,
            String accessToken, String xuid);
    private static native void retryStartup();
    private static native void exitStartup();
    private View glyvorStartupOverlay;
    private android.widget.TextView glyvorStartupMessage;
    private android.widget.ProgressBar glyvorStartupProgress;""",
        "Java JNI declarations")
    text = once(text,
        "        onStorage(sharedFolder(this));\n        super.onCreate(savedInstanceState);",
        """        onStorage(sharedFolder(this));
        // Read the selected account from Glyvor's Java account store after the native
        // library is loaded. Never place access tokens in Intent extras.
        Account account = Accounts.getCurrent();
        if (account != null) {
            boolean local = account.isLocal();
            String provider = local ? "local"
                    : account.authType == AuthType.ELY_BY ? "elyby" : "microsoft";
            onAccount(provider, account.username,
                    local ? "" : account.profileId,
                    local ? "" : account.accessToken,
                    account.xuid);
        }
        super.onCreate(savedInstanceState);""",
        "Java account hand-off")
    text = once(text,
        """    public void firstFrame() {
        StartupRecovery.shown(this);
        showFirstFrame();
    }""",
        """    public void firstFrame() {
        StartupRecovery.shown(this);
        runOnUiThread(() -> {
            if (glyvorStartupOverlay != null) glyvorStartupOverlay.setVisibility(View.GONE);
        });
        showFirstFrame();
    }

    public void startupStatus(String message, int percent) {
        runOnUiThread(() -> {
            FrameLayout root = (FrameLayout) findViewById(android.R.id.content);
            if (root == null) return;
            if (glyvorStartupOverlay == null) {
                FrameLayout overlay = new FrameLayout(this);
                overlay.setBackgroundColor(android.graphics.Color.rgb(12, 14, 19));
                android.widget.LinearLayout panel = new android.widget.LinearLayout(this);
                panel.setOrientation(android.widget.LinearLayout.VERTICAL);
                int pad = (int) (24 * getResources().getDisplayMetrics().density + 0.5f);
                panel.setPadding(pad, pad, pad, pad);
                android.widget.TextView heading = new android.widget.TextView(this);
                heading.setText("Glyvor");
                heading.setTextColor(android.graphics.Color.WHITE);
                heading.setTextSize(22);
                heading.setTypeface(null, android.graphics.Typeface.BOLD);
                panel.addView(heading);
                glyvorStartupMessage = new android.widget.TextView(this);
                glyvorStartupMessage.setTextColor(android.graphics.Color.rgb(220, 224, 232));
                glyvorStartupMessage.setTextSize(14);
                android.widget.LinearLayout.LayoutParams mp = new android.widget.LinearLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
                mp.topMargin = pad / 2;
                panel.addView(glyvorStartupMessage, mp);
                glyvorStartupProgress = new android.widget.ProgressBar(
                        this, null, android.R.attr.progressBarStyleHorizontal);
                glyvorStartupProgress.setMax(100);
                android.widget.LinearLayout.LayoutParams pp = new android.widget.LinearLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
                pp.topMargin = pad;
                panel.addView(glyvorStartupProgress, pp);
                FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                        android.view.Gravity.CENTER);
                cp.setMargins(pad, pad, pad, pad);
                overlay.addView(panel, cp);
                root.addView(overlay, new FrameLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT));
                glyvorStartupOverlay = overlay;
            }
            glyvorStartupMessage.setText(message);
            glyvorStartupProgress.setIndeterminate(percent < 0);
            if (percent >= 0) glyvorStartupProgress.setProgress(Math.max(0, Math.min(100, percent)));
            glyvorStartupOverlay.setVisibility(View.VISIBLE);
            drawn = true;
            root.invalidate();
        });
    }

    public void startupError(String message) {
        runOnUiThread(() -> {
            drawn = true;
            if (glyvorStartupOverlay != null) glyvorStartupOverlay.setVisibility(View.VISIBLE);
            new AlertDialog.Builder(this)
                    .setTitle("Game preparation failed")
                    .setMessage(message)
                    .setCancelable(false)
                    .setNegativeButton("Exit", (dialog, which) -> exitStartup())
                    .setPositiveButton("Retry", (dialog, which) -> retryStartup())
                    .show();
        });
    }""",
        "Java progress and retry UI")
    path.write_text(text, encoding="utf-8")
