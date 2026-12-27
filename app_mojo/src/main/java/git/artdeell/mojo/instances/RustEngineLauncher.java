package git.artdeell.mojo.instances;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import androidx.appcompat.app.AlertDialog;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

import git.artdeell.mojo.R;
import git.artdeell.mojo.Tools;

/** Launches Starling's native engine inside the Glyvor application. */
public final class RustEngineLauncher {
    private static final String PREFS = "starling_engine";
    private static final String DATA_PATH = "instance_data_path";
    private static final int VULKAN_1_3_3 = 0x400003;

    private RustEngineLauncher() {
    }

    public static void launch(Activity activity, Instance instance) {
        if (Build.VERSION.SDK_INT < 26 || !hasArm64() ||
                !activity.getPackageManager().hasSystemFeature(
                        "android.hardware.vulkan.version", VULKAN_1_3_3)) {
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

            Intent intent = new Intent(activity, io.github.juanluci.starling.GameActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(intent);
        } catch (Exception error) {
            Tools.showError(activity, error);
        }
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
