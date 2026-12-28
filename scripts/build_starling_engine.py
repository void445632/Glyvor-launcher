#!/usr/bin/env python3
"""Build and stage Starling 0.9.3 as Glyvor's embedded Rust engine."""
from __future__ import annotations

import importlib.util
import os
import re
import shutil
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "starling"
PACKAGE = SOURCE / "packaging" / "android"
JAVA = PACKAGE / "java" / "io" / "github" / "juanluci" / "starling"


def once(text: str, old: str, new: str, where: str) -> str:
    count = text.count(old)
    if count != 1:
        raise RuntimeError(f"{where}: expected one source match, found {count}")
    return text.replace(old, new, 1)


def patch_rust() -> None:
    path = SOURCE / "crates/sunrise-client/src/android.rs"
    text = path.read_text(encoding="utf-8")
    text = once(
        text,
        """        let private = APP
            .get()
            .and_then(AndroidApp::internal_data_path)
            .unwrap_or_else(|| PathBuf::from("/data/local/tmp/sunrise"));""",
        """        let private = std::env::var_os("GLYVOR_STARLING_PRIVATE")
            .map(PathBuf::from)
            .or_else(|| APP.get().and_then(AndroidApp::internal_data_path).map(|dir| dir.join("starling")))
            .unwrap_or_else(|| PathBuf::from("/data/local/tmp/sunrise"));""",
        "Rust first-frame private directory",
    )
    text = once(
        text,
        """    let private: PathBuf = app
        .internal_data_path()
        .unwrap_or_else(|| PathBuf::from("/data/local/tmp/sunrise"));""",
        """    let private: PathBuf = std::env::var_os("GLYVOR_STARLING_PRIVATE")
        .map(PathBuf::from)
        .or_else(|| app.internal_data_path().map(|dir| dir.join("starling")))
        .unwrap_or_else(|| PathBuf::from("/data/local/tmp/sunrise"));""",
        "Rust private directory",
    )
    path.write_text(text, encoding="utf-8")



def patch_jre_extractor() -> None:
    """Extract JRE links safely on Android shared storage."""
    path = SOURCE / "crates/starling-account/src/java.rs"
    text = path.read_text(encoding="utf-8")

    marker = "/// A " + chr(96) + ".tar.xz" + chr(96) + " into " + chr(96) + "dir" + chr(96) + ", through a sibling folder renamed once whole. Entries stay inside it;"
    helpers = r'''
/// A safe relative member path for a pinned runtime archive.
fn safe_archive_path(path: &Path) -> Result<PathBuf, String> {
    let mut clean = PathBuf::new();
    if path.is_absolute() {
        return Err(format!("The Java runtime's archive names {}", path.display()));
    }
    for component in path.components() {
        match component {
            Component::Normal(part) => clean.push(part),
            Component::CurDir => {}
            _ => return Err(format!("The Java runtime's archive names {}", path.display())),
        }
    }
    if clean.as_os_str().is_empty() {
        return Err("The Java runtime's archive contains an empty path".into());
    }
    Ok(clean)
}

/// Report the underlying OS error as well as tar-rs' generic unpack context.
fn error_chain(error: &dyn std::error::Error) -> String {
    let mut messages = vec![error.to_string()];
    let mut source = error.source();
    while let Some(cause) = source {
        messages.push(cause.to_string());
        source = cause.source();
    }
    messages.join(": ")
}

/// Publish hard links only after their targets have been unpacked. Some Android file
/// systems do not support hard links; for regular files, an independent copy is equivalent
/// for the runtime and preserves the archive contents.
fn unpack_hard_links(staging: &Path, links: Vec<(PathBuf, PathBuf)>) -> Result<(), String> {
    let root = fs::canonicalize(staging).map_err(|e| format!("{}: {e}", staging.display()))?;
    let mut pending = links;
    while !pending.is_empty() {
        let mut next = Vec::new();
        let mut completed = 0usize;
        for (member, target) in pending {
            let destination = staging.join(safe_archive_path(&member)?);
            let source = staging.join(safe_archive_path(&target)?);
            let source_metadata = match fs::symlink_metadata(&source) {
                Ok(metadata) => metadata,
                Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
                    next.push((member, target));
                    continue;
                }
                Err(error) => {
                    return Err(format!("{}: {}", source.display(), error_chain(&error)));
                }
            };
            let canonical_source = fs::canonicalize(&source)
                .map_err(|e| format!("{}: {e}", source.display()))?;
            if !canonical_source.starts_with(&root) {
                return Err(format!(
                    "The Java runtime's hard link escapes its extraction folder: {}",
                    member.display()
                ));
            }
            let parent = destination
                .parent()
                .ok_or("The Java runtime's hard link has no parent folder")?;
            fs::create_dir_all(parent).map_err(|e| format!("{}: {e}", parent.display()))?;
            let canonical_parent =
                fs::canonicalize(parent).map_err(|e| format!("{}: {e}", parent.display()))?;
            if !canonical_parent.starts_with(&root) {
                return Err(format!(
                    "The Java runtime's hard link escapes its extraction folder: {}",
                    member.display()
                ));
            }
            match fs::symlink_metadata(&destination) {
                Ok(_) => fs::remove_file(&destination)
                    .map_err(|e| format!("{}: {e}", destination.display()))?,
                Err(error) if error.kind() == std::io::ErrorKind::NotFound => {}
                Err(error) => {
                    return Err(format!(
                        "{}: {}",
                        destination.display(),
                        error_chain(&error)
                    ));
                }
            }
            match fs::hard_link(&source, &destination) {
                Ok(()) => {}
                Err(link_error)
                    if source_metadata.is_file() && !source_metadata.file_type().is_symlink() =>
                {
                    fs::copy(&canonical_source, &destination).map_err(|copy_error| {
                        format!(
                            "{}: hard link failed ({link_error}); copy fallback failed ({copy_error})",
                            destination.display()
                        )
                    })?;
                }
                Err(error) => {
                    return Err(format!(
                        "{}: hard link from {} failed: {}",
                        destination.display(),
                        source.display(),
                        error_chain(&error)
                    ));
                }
            }
            completed += 1;
        }
        if !next.is_empty() && completed == 0 {
            let (member, target) = &next[0];
            return Err(format!(
                "The Java runtime has an unresolved hard link: {} -> {}",
                member.display(),
                target.display()
            ));
        }
        pending = next;
    }
    Ok(())
}

/// Resolve a relative symbolic-link target from the member's parent, without allowing
/// the result to leave the runtime folder.
fn resolve_symlink_target(member: &Path, target: &Path) -> Result<PathBuf, String> {
    if target.is_absolute() || target.as_os_str().is_empty() {
        return Err(format!(
            "The Java runtime has an invalid symbolic link: {} -> {}",
            member.display(),
            target.display()
        ));
    }
    let mut clean = PathBuf::new();
    let combined = member.parent().unwrap_or(Path::new("")).join(target);
    for component in combined.components() {
        match component {
            Component::Normal(part) => clean.push(part),
            Component::CurDir => {}
            Component::ParentDir => {
                if !clean.pop() {
                    return Err(format!(
                        "The Java runtime's symbolic link escapes its extraction folder: {} -> {}",
                        member.display(),
                        target.display()
                    ));
                }
            }
            _ => {
                return Err(format!(
                    "The Java runtime has an invalid symbolic link: {} -> {}",
                    member.display(),
                    target.display()
                ));
            }
        }
    }
    if clean.as_os_str().is_empty() {
        return Err(format!(
            "The Java runtime has an empty symbolic-link target: {}",
            member.display()
        ));
    }
    Ok(clean)
}

/// Copy a directory target when materialising a symbolic link on shared Android storage.
fn copy_link_directory(source: &Path, destination: &Path) -> Result<(), String> {
    if destination.starts_with(source) {
        return Err(format!(
            "The Java runtime has a recursive directory symbolic link: {}",
            destination.display()
        ));
    }
    fs::create_dir_all(destination).map_err(|e| format!("{}: {e}", destination.display()))?;
    for item in fs::read_dir(source).map_err(|e| format!("{}: {e}", source.display()))? {
        let item = item.map_err(|e| e.to_string())?;
        let source_item = item.path();
        let destination_item = destination.join(item.file_name());
        let metadata = fs::symlink_metadata(&source_item)
            .map_err(|e| format!("{}: {e}", source_item.display()))?;
        if metadata.is_dir() && !metadata.file_type().is_symlink() {
            copy_link_directory(&source_item, &destination_item)?;
        } else if metadata.is_file() {
            fs::copy(&source_item, &destination_item)
                .map_err(|e| format!("{}: {e}", destination_item.display()))?;
        } else {
            return Err(format!(
                "The Java runtime's symbolic link contains an unsupported entry: {}",
                source_item.display()
            ));
        }
    }
    Ok(())
}

/// Materialise symbolic links as ordinary copies. Android shared storage rejects symlink()
/// with EPERM, while these JDK links are aliases for runtime and licence files.
fn unpack_symbolic_links(
    staging: &Path,
    links: Vec<(PathBuf, PathBuf)>,
) -> Result<(), String> {
    let root = fs::canonicalize(staging).map_err(|e| format!("{}: {e}", staging.display()))?;
    let mut pending = links;
    while !pending.is_empty() {
        let mut next = Vec::new();
        let mut completed = 0usize;
        for (member, target) in pending {
            let destination = staging.join(safe_archive_path(&member)?);
            let source = staging.join(safe_archive_path(&target)?);
            let source_metadata = match fs::symlink_metadata(&source) {
                Ok(metadata) => metadata,
                Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
                    next.push((member, target));
                    continue;
                }
                Err(error) => {
                    return Err(format!("{}: {}", source.display(), error_chain(&error)));
                }
            };
            let canonical_source = fs::canonicalize(&source)
                .map_err(|e| format!("{}: {e}", source.display()))?;
            if !canonical_source.starts_with(&root) {
                return Err(format!(
                    "The Java runtime's symbolic link escapes its extraction folder: {}",
                    member.display()
                ));
            }
            let parent = destination
                .parent()
                .ok_or("The Java runtime's symbolic link has no parent folder")?;
            fs::create_dir_all(parent).map_err(|e| format!("{}: {e}", parent.display()))?;
            let canonical_parent =
                fs::canonicalize(parent).map_err(|e| format!("{}: {e}", parent.display()))?;
            if !canonical_parent.starts_with(&root) {
                return Err(format!(
                    "The Java runtime's symbolic link escapes its extraction folder: {}",
                    member.display()
                ));
            }
            match fs::symlink_metadata(&destination) {
                Ok(_) => {
                    return Err(format!(
                        "The Java runtime's symbolic link conflicts with an extracted entry: {}",
                        member.display()
                    ));
                }
                Err(error) if error.kind() == std::io::ErrorKind::NotFound => {}
                Err(error) => {
                    return Err(format!(
                        "{}: {}",
                        destination.display(),
                        error_chain(&error)
                    ));
                }
            }
            if source_metadata.is_file() {
                fs::copy(&canonical_source, &destination)
                    .map_err(|e| format!("{}: {e}", destination.display()))?;
            } else if source_metadata.is_dir() {
                copy_link_directory(&canonical_source, &destination)?;
            } else {
                return Err(format!(
                    "The Java runtime's symbolic link target is not a file or folder: {}",
                    source.display()
                ));
            }
            completed += 1;
        }
        if !next.is_empty() && completed == 0 {
            let (member, target) = &next[0];
            return Err(format!(
                "The Java runtime has an unresolved symbolic link: {} -> {}",
                member.display(),
                target.display()
            ));
        }
        pending = next;
    }
    Ok(())
}

'''
    helpers = helpers.replace("fs::", "std::fs::")
    if text.count(marker) != 1:
        raise RuntimeError("JRE extractor: expected one unpack() documentation marker")
    text = text.replace(marker, helpers + "\n" + marker, 1)

    old_loop = r'''        for entry in entries.entries().map_err(|e| e.to_string())? {
            let mut entry = entry.map_err(|e| e.to_string())?;
            let path = entry.path().map_err(|e| e.to_string())?.into_owned();
            if path
                .components()
                .any(|c| !matches!(c, Component::Normal(_) | Component::CurDir))
            {
                return Err(format!(
                    "The Java runtime's archive names {}",
                    path.display()
                ));
            }
            if entry.header().entry_type().is_symlink() && !cfg!(unix) {
                continue;
            }
            entry
                .unpack_in(&staging)
                .map_err(|e| format!("{}: {e}", path.display()))?;
        }'''
    new_loop = r'''        let mut hard_links = Vec::new();
        let mut symbolic_links = Vec::new();
        for entry in entries.entries().map_err(|e| e.to_string())? {
            let mut entry = entry.map_err(|e| e.to_string())?;
            let path = entry.path().map_err(|e| e.to_string())?.into_owned();
            // Tarballs may include an explicit root directory (./). It maps to
            // the staging directory itself and must not be treated as an empty file path.
            if entry.header().entry_type().is_dir()
                && path == Path::new(".")
            {
                continue;
            }
            let member = safe_archive_path(&path)?;
            if entry.header().entry_type().is_symlink() {
                let link_target = entry
                    .link_name()
                    .map_err(|e| format!("{}: {}", path.display(), error_chain(&e)))?
                    .ok_or_else(|| format!("{}: symbolic link has no target", path.display()))?
                    .into_owned();
                let target = resolve_symlink_target(&member, &link_target)?;
                symbolic_links.push((member, target));
                continue;
            }
            if entry.header().entry_type().is_hard_link() {
                let target = entry
                    .link_name()
                    .map_err(|e| format!("{}: {}", path.display(), error_chain(&e)))?
                    .ok_or_else(|| {
                        format!("{}: hard link has no target", path.display())
                    })?
                    .into_owned();
                safe_archive_path(&target)?;
                hard_links.push((member, target));
                continue;
            }
            entry.unpack_in(&staging).map_err(|e| {
                format!("{}: {}", path.display(), error_chain(&e))
            })?;
        }
        unpack_hard_links(&staging, hard_links)?;
        unpack_symbolic_links(&staging, symbolic_links)?;
'''
    if text.count(old_loop) != 1:
        raise RuntimeError(f"JRE extractor: expected one extraction loop, found {text.count(old_loop)}")
    text = text.replace(old_loop, new_loop, 1)

    text = once(
        text,
        "        if cfg!(unix) {\n            assert_eq!(\n                std::fs::read(jre.join(\"legal/jdk.net/LICENSE\")).unwrap(),\n                b\"GPL\"\n            );\n        }",
        "        let alias = jre.join(\"legal/jdk.net/LICENSE\");\n        let alias_metadata = std::fs::symlink_metadata(&alias).unwrap();\n        assert!(alias_metadata.is_file());\n        assert!(!alias_metadata.file_type().is_symlink());\n        assert_eq!(std::fs::read(alias).unwrap(), b\"GPL\");",
        "JRE symbolic-link materialisation test",
    )
    text = once(
        text,
        "/// links are made where the system has them (they are only the licence files' copies).",
        "/// symbolic links are copied as ordinary entries for Android shared-storage compatibility.",
        "JRE Android shared-storage documentation",
    )
    path.write_text(text, encoding="utf-8")

def patch_java() -> None:
    (JAVA / "AmberHome.java").write_text(
        """package io.github.juanluci.starling;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

final class AmberHome {
    private static final String PREFS = "starling_engine";
    private static final String DATA_PATH = "instance_data_path";
    private AmberHome() {}

    private static String instancePath(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String path = prefs.getString(DATA_PATH, null);
        return path == null || path.trim().isEmpty() ? null : path.trim();
    }

    static boolean hasInstancePath(Context context) {
        return instancePath(context) != null;
    }

    /** The game-visible folder; may be an instance folder on shared storage. */
    static File dir(Context context) {
        String path = instancePath(context);
        File folder = path == null ? privateDir(context) : new File(path);
        if (!folder.isDirectory() && !folder.mkdirs() && !folder.isDirectory()) {
            android.util.Log.e("starling", "Cannot create instance folder: " + folder);
        }
        return folder;
    }

    /**
     * Executable/runtime data must live in the app-private data partition, never in
     * /storage/emulated/0: Android mounts shared storage noexec and dlopen of libjli.so fails.
     * Keep a separate internal directory per launcher instance so instances do not collide.
     */
    static File privateDir(Context context) {
        String identity = instancePath(context);
        if (identity == null) {
            identity = "default";
        } else {
            try {
                identity = new File(identity).getCanonicalPath();
            } catch (java.io.IOException e) {
                identity = new File(identity).getAbsolutePath();
            }
        }
        final String key;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(identity.getBytes(StandardCharsets.UTF_8));
            final char[] digits = "0123456789abcdef".toCharArray();
            char[] encoded = new char[digest.length * 2];
            for (int i = 0; i < digest.length; i++) {
                int value = digest[i] & 0xff;
                encoded[i * 2] = digits[value >>> 4];
                encoded[i * 2 + 1] = digits[value & 0x0f];
            }
            key = new String(encoded);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException("Cannot identify this Starling instance", e);
        }
        File root = new File(context.getFilesDir(), "glyvor/starling-instances");
        File folder = new File(root, key);
        if (!folder.isDirectory() && !folder.mkdirs() && !folder.isDirectory()) {
            throw new IllegalStateException("Cannot create app-private Starling folder: " + folder);
        }
        return folder;
    }
}
""",
        encoding="utf-8",
    )

    for name in ("StarlingActivity.java", "DiagnosticsActivity.java"):
        path = JAVA / name
        text = path.read_text(encoding="utf-8")
        text = once(
            text,
            "package io.github.juanluci.starling;\n",
            "package io.github.juanluci.starling;\n\nimport git.artdeell.mojo.R;\n",
            f"{name} host R import",
        )
        path.write_text(text, encoding="utf-8")

    replacements = {
        "NativeMods.java": [("context.getFilesDir()", "AmberHome.privateDir(context)")],
        "UpdateProvider.java": [("getContext().getFilesDir()", "AmberHome.privateDir(getContext())")],
        "GameFolderProvider.java": [("context.getFilesDir()", "AmberHome.dir(context)")],
        "SunriseImport.java": [("activity.getFilesDir()", "AmberHome.privateDir(activity)")],
        "StartupRecovery.java": [("context.getFilesDir()", "AmberHome.privateDir(context)")],
        "LauncherActivity.java": [
            ("context.getFilesDir()", "AmberHome.privateDir(context)"),
            ("activity.getFilesDir()", "AmberHome.privateDir(activity)"),
        ],
        "DiagnosticsActivity.java": [
            ("new File(getFilesDir(),", "new File(AmberHome.privateDir(this),"),
            ("GameFolder.choose(getFilesDir(),", "GameFolder.choose(AmberHome.dir(this),"),
            ("getFilesDir().getAbsolutePath()", "AmberHome.privateDir(this).getAbsolutePath()"),
        ],
        "StarlingActivity.java": [
            ("GameFolder.choose(getFilesDir(),", "GameFolder.choose(AmberHome.dir(this),"),
        ],
    }
    for name, edits in replacements.items():
        path = JAVA / name
        text = path.read_text(encoding="utf-8")
        for old, new in edits:
            if old not in text:
                raise RuntimeError(f"{name}: expected data directory reference missing: {old}")
            text = text.replace(old, new)
        if "getFilesDir()" in text:
            raise RuntimeError(f"{name}: unpatched getFilesDir() reference remains")
        path.write_text(text, encoding="utf-8")

    path = JAVA / "StarlingActivity.java"
    text = path.read_text(encoding="utf-8")
    text = once(
        text,
        """        try {
            Os.setenv("RUST_MIN_STACK",
                    android.os.Process.is64Bit() ? "16777216" : "8388608", false);
        } catch (ErrnoException e) {
            // std's default then.
        }
        String stamp = NativeMods.stamp(this);""",
        """        try {
            Os.setenv("RUST_MIN_STACK",
                    android.os.Process.is64Bit() ? "16777216" : "8388608", false);
            Os.setenv("GLYVOR_STARLING_PRIVATE", AmberHome.privateDir(this).getAbsolutePath(), true);
        } catch (ErrnoException e) {
            android.util.Log.e("starling", "Cannot set Rust instance folder", e);
        }
        String stamp = NativeMods.stamp(this);""",
        "NativeActivity Rust instance environment",
    )
    start = text.index("    static String sharedFolder(Context context) {")
    end = text.index("\n    }", start) + len("\n    }")
    text = text[:start] + """    static String sharedFolder(Context context) {
        // Keep the launcher's instance folder for game data; executable files stay private.
        return AmberHome.hasInstancePath(context) ? AmberHome.dir(context).getAbsolutePath() : null;
    }""" + text[end:]
    text = once(
        text,
        """    public boolean releaseBuild() {
        return (getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)
                == 0;
    }""",
        """    public boolean releaseBuild() {
        // Starling engine updates are distributed with the Glyvor APK.
        return false;
    }""",
        "disable standalone Starling updater",
    )
    path.write_text(text, encoding="utf-8")


def copy_file(source: Path, destination: Path) -> None:
    destination.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(source, destination)


def copy_tree(source: Path, destination: Path) -> None:
    shutil.rmtree(destination, ignore_errors=True)
    shutil.copytree(source, destination)


def build(profile: str, output: Path) -> None:
    if not (SOURCE / ".git").exists():
        raise RuntimeError("Starling submodule missing; initialize submodules first")
    module_path = PACKAGE / "build_apk.py"
    if not module_path.is_file():
        raise RuntimeError("Starling source does not match the pinned 0.9.3 layout")

    patch_rust()
    patch_jre_extractor()
    patch_java()

    spec = importlib.util.spec_from_file_location("glyvor_starling_build", module_path)
    if spec is None or spec.loader is None:
        raise RuntimeError("Cannot import Starling Android build module")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)

    sdk_value = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk_value:
        raise RuntimeError("ANDROID_HOME / ANDROID_SDK_ROOT is not set")
    sdk = Path(sdk_value)
    ndk = Path(os.environ.get("ANDROID_NDK_HOME") or sdk / "ndk" / module.NDK)
    required = (
        ndk,
        sdk / "build-tools" / module.BUILD_TOOLS,
        sdk / "platforms" / f"android-{module.PLATFORM}" / "android.jar",
    )
    missing = [str(path) for path in required if not path.exists()]
    if missing:
        raise RuntimeError("Android build dependency missing: " + ", ".join(missing))

    output.mkdir(parents=True, exist_ok=True)
    module.build_library(profile, ndk, sdk, module.ABI)
    triple = module.TARGETS[module.ABI][0]
    profile_dir = "debug" if profile == "dev" else profile
    built = SOURCE / "target" / triple / profile_dir / f"lib{module.LIBRARY}.so"
    if not built.is_file():
        raise RuntimeError(f"Rust engine output missing: {built}")

    jni = output / "jniLibs" / module.ABI
    jni.mkdir(parents=True, exist_ok=True)
    module.run(
        module.ndk_tool(ndk, "llvm-strip"), "--strip-unneeded",
        "-o", jni / f"lib{module.LIBRARY}.so", built,
    )

    native = output / "native-work"
    native.mkdir(parents=True, exist_ok=True)
    libraries = {}
    libraries.update(module.build_launchers(ndk, native, module.ABI))
    libraries.update(module.build_adrenotools(ndk, native, module.ABI))
    for name, source in libraries.items():
        if name == "libc++_shared.so" and (jni / name).exists():
            continue
        copy_file(Path(source), jni / name)

    asset_work = output / "asset-work"
    asset_work.mkdir(parents=True, exist_ok=True)
    assets = module.assets(asset_work, module.ABI)
    copy_tree(assets, output / "assets")
    copy_tree(PACKAGE / "java", output / "java")

    res = output / "res"
    shutil.rmtree(res, ignore_errors=True)
    for name in ("diagnostics.xml", "folders.xml", "themes.xml"):
        copy_file(PACKAGE / "res" / "values" / name, res / "values" / name)
    copy_file(PACKAGE / "res" / "values-v31" / "themes.xml",
              res / "values-v31" / "themes.xml")

    source_theme = (SOURCE / "crates/sunrise-theme/src/lib.rs").read_text(encoding="utf-8")
    dark = source_theme.split("pub const DARK: Palette = Palette {", 1)[1].split("};", 1)[0]
    colors = dict(re.findall(r"(\w+): 0x([0-9a-fA-F]{6})", dark))
    names = ("page", "rule", "ink", "ink_soft", "accent", "on_accent")
    if not all(name in colors for name in names):
        raise RuntimeError("Starling theme palette has changed; resource generation stopped")
    values = "\n".join(
        f'<color name="starling_{name}">#{colors[name]}</color>' for name in names
    )
    (res / "values").mkdir(parents=True, exist_ok=True)
    (res / "values" / "starling-colors.xml").write_text(
        f"<resources>\n{values}\n</resources>\n", encoding="utf-8"
    )

    licenses = output / "assets" / "licenses" / "starling"
    licenses.mkdir(parents=True, exist_ok=True)
    for name in ("LICENSE", "LICENSING.md", "THIRD_PARTY_NOTICES.md"):
        copy_file(SOURCE / name, licenses / name)
    imports = SOURCE / "LICENSES" / "IMPORTS"
    if imports.is_dir():
        copy_tree(imports, licenses / "IMPORTS")

    shutil.rmtree(native, ignore_errors=True)
    shutil.rmtree(output / "asset-work", ignore_errors=True)
    print(f"Starling {module.VERSION_NAME} embedded engine staged at {output}", flush=True)


if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser()
    parser.add_argument("--profile", choices=("quick", "fast", "release"), default="quick")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    build(args.profile, args.output.resolve())
