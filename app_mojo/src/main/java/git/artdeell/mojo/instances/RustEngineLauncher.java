package git.artdeell.mojo.instances;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;

import com.kdt.mcgui.ProgressLayout;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

import git.artdeell.mojo.R;
import git.artdeell.mojo.authenticator.AuthType;
import git.artdeell.mojo.authenticator.BackgroundLogin;
import git.artdeell.mojo.authenticator.listener.LoginListener;
import git.artdeell.mojo.authenticator.accounts.Account;
import git.artdeell.mojo.authenticator.accounts.Accounts;
import git.artdeell.mojo.extra.ExtraConstants;
import git.artdeell.mojo.extra.ExtraCore;
import git.artdeell.mojo.Tools;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Launches Starling's native engine inside the Glyvor application. */
public final class RustEngineLauncher {
    private static final String PREFS = "starling_engine";
    private static final String DATA_PATH = "instance_data_path";
    // Android encodes Vulkan as (major << 22) | (minor << 12) | patch: 0x400003 is 1.0.3.
    private static final int MIN_VULKAN_API_VERSION = 0x400003;
    private static final AtomicBoolean LAUNCHING = new AtomicBoolean(false);

    private RustEngineLauncher() {
    }

    public static void launch(Activity activity, Instance instance) {
        if (Build.VERSION.SDK_INT < 26 || !hasArm64() ||
                !activity.getPackageManager().hasSystemFeature(
                        "android.hardware.vulkan.version", MIN_VULKAN_API_VERSION)) {
            new AlertDialog.Builder(activity)
                    .setTitle(R.string.rust_engine_unsupported_title)
                    .setMessage(R.string.rust_engine_unsupported_message)
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
            return;
        }

        try {
            File data = instance.getStarlingDirectory();
            if (!data.isDirectory() && !data.mkdirs()) {
                throw new java.io.IOException("Cannot create " + data.getAbsolutePath());
            }
            String path = data.getCanonicalPath();

            SharedPreferences preferences = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (!preferences.edit().putString(DATA_PATH, path).commit()) {
                throw new java.io.IOException("Cannot save the active Rust instance path");
            }

            File config = new File(data, "android-launcher.json");
            JSONObject settings = config.isFile() ? new JSONObject(readText(config)) : new JSONObject();
            settings.put("open_directly", true);
            if (!settings.has("profile")) settings.put("profile", 0);
            if (!settings.has("onboarding")) settings.put("onboarding", "complete");

            File temporary = new File(data, "android-launcher.json.tmp");
            try (FileOutputStream output = new FileOutputStream(temporary)) {
                output.write(settings.toString(2).getBytes(StandardCharsets.UTF_8));
                output.getFD().sync();
            }
            if (config.exists() && !config.delete()) {
                throw new java.io.IOException("Cannot replace " + config.getAbsolutePath());
            }
            if (!temporary.renameTo(config)) {
                throw new java.io.IOException("Cannot activate " + config.getAbsolutePath());
            }

            Account account = Accounts.getCurrent();
            if (account == null) {
                Toast.makeText(activity, R.string.no_saved_accounts, Toast.LENGTH_LONG).show();
                ExtraCore.setValue(ExtraConstants.SELECT_AUTH_METHOD, true);
                return;
            }

            if (!account.isLocal()) {
                if (account.authType == null || !account.authType.requiresLogin()) {
                    Toast.makeText(activity,
                            "Jenis akun online ini tidak didukung oleh engine.",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                if (account.accessToken == null || account.accessToken.isEmpty()
                        || account.expiresAt <= System.currentTimeMillis() + 30_000L) {
                    if (account.refreshToken == null || account.refreshToken.trim().isEmpty()
                            || "0".equals(account.refreshToken)) {
                        Toast.makeText(activity,
                                "Sesi akun sudah kedaluwarsa. Silakan masuk kembali.",
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                    refreshAccountThenLaunch(activity, account);
                    return;
                }
                if (account.profileId == null ||
                        !account.profileId.replace("-", "").matches("(?i)[0-9a-f]{32}")) {
                    throw new java.io.IOException("Akun memiliki UUID profil yang tidak valid.");
                }
            }

            startAfterJavaDownload(activity);
        } catch (Exception error) {
            Tools.showError(activity, error);
        }
    }

    private static void refreshAccountThenLaunch(Activity activity, Account account) {
        if (!LAUNCHING.compareAndSet(false, true)) {
            Toast.makeText(activity, "Account refresh is already running.", Toast.LENGTH_LONG).show();
            return;
        }
        AtomicInteger maximum = new AtomicInteger(1);
        ProgressLayout.setProgress(ProgressLayout.AUTHENTICATE, 0, "Refreshing Minecraft account session…");
        try {
            BackgroundLogin login = account.authType.createAuth();
            login.refreshAccount(new LoginListener() {
                @Override
                public void onLoginDone(Account updated) {
                    ProgressLayout.clearProgress(ProgressLayout.AUTHENTICATE);
                    LAUNCHING.set(false);
                    if (activity.isFinishing()) return;
                    if (updated == null || updated.isLocal()) {
                        Toast.makeText(activity, "The account session could not be refreshed.", Toast.LENGTH_LONG).show();
                        return;
                    }
                    startAfterJavaDownload(activity);
                }

                @Override
                public void onLoginError(Throwable error) {
                    ProgressLayout.clearProgress(ProgressLayout.AUTHENTICATE);
                    LAUNCHING.set(false);
                    if (!activity.isFinishing()) Tools.showError(activity, error);
                }

                @Override
                public void onLoginProgress(int step) {
                    int total = Math.max(1, maximum.get());
                    int percent = Math.max(0, Math.min(100, step * 100 / total));
                    ProgressLayout.setProgress(ProgressLayout.AUTHENTICATE, percent,
                            "Refreshing Minecraft account session…");
                }

                @Override
                public void setMaxLoginProgress(int max) {
                    maximum.set(Math.max(1, max));
                }
            }, account);
        } catch (Exception error) {
            ProgressLayout.clearProgress(ProgressLayout.AUTHENTICATE);
            LAUNCHING.set(false);
            if (!activity.isFinishing()) Tools.showError(activity, error);
        }
    }

    /**
     * The Java launcher owns the pinned Mojang download before Starling starts.
     * Starling sees its normal files marker and proceeds directly to preparation.
     */
    private static void startAfterJavaDownload(Activity activity) {
        if (!LAUNCHING.compareAndSet(false, true)) {
            Toast.makeText(activity, "Game files are already being prepared.", Toast.LENGTH_LONG).show();
            return;
        }
        ProgressLayout.setProgress(ProgressLayout.DOWNLOAD_GAME, 0, "Checking Glyvor Engine files…");
        Thread worker = new Thread(() -> {
            try {
                File privateDir = io.github.juanluci.starling.AmberHome.privateDir(activity);
                File minecraftRoot = new File(privateDir, "minecraft");
                StarlingFilesDownloader.ensure(activity, minecraftRoot,
                        (percent, completed, total, doneBytes, totalBytes) -> {
                            String message = "Glyvor Engine files: " + percent + "% (" + completed + "/" + total + ")";
                            ProgressLayout.setProgress(ProgressLayout.DOWNLOAD_GAME, percent, message);
                        });
                activity.runOnUiThread(() -> {
                    ProgressLayout.clearProgress(ProgressLayout.DOWNLOAD_GAME);
                    LAUNCHING.set(false);
                    if (activity.isFinishing()) return;
                    try {
                        Intent intent = new Intent(activity, io.github.juanluci.starling.GameActivity.class);
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        activity.startActivity(intent);
                    } catch (Exception error) {
                        Tools.showError(activity, error);
                    }
                });
            } catch (Exception error) {
                activity.runOnUiThread(() -> {
                    ProgressLayout.clearProgress(ProgressLayout.DOWNLOAD_GAME);
                    LAUNCHING.set(false);
                    if (!activity.isFinishing()) Tools.showError(activity, error);
                });
            }
        }, "glyvor-starling-download");
        worker.start();
    }

    private static String readText(File file) throws java.io.IOException {
        try (FileInputStream input = new FileInputStream(file);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            return output.toString("UTF-8");
        }
    }

    private static boolean hasArm64() {
        for (String abi : Build.SUPPORTED_ABIS) {
            if ("arm64-v8a".equals(abi)) return true;
        }
        return false;
    }
}
