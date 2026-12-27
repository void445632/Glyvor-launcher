package git.artdeell.mojo.instances;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;

import androidx.appcompat.app.AlertDialog;

import git.artdeell.mojo.R;
import git.artdeell.mojo.Tools;

/**
 * Opens Starling as a separate Rust-based game application.
 *
 * Starling owns its own launcher, profiles, worlds and settings; it is not
 * embedded into Glyvor's Java instance model.
 */
public final class StarlingRustBridge {
    private static final String[] STARLING_PACKAGES = {
            "io.github.juanluci.starling",
            "io.github.juanluci.starling.preview",
            "io.github.juanluci.starling.dev"
    };
    private static final String RELEASES_URL =
            "https://github.com/starling-client/starling/releases/latest";

    private StarlingRustBridge() {
    }

    public static void open(Activity activity) {
        for (String packageName : STARLING_PACKAGES) {
            Intent launchIntent = activity.getPackageManager()
                    .getLaunchIntentForPackage(packageName);
            if (launchIntent == null) {
                continue;
            }

            try {
                activity.startActivity(launchIntent);
                return;
            } catch (ActivityNotFoundException ignored) {
                // Try another installed Starling build before showing the install prompt.
            }
        }

        new AlertDialog.Builder(activity)
                .setTitle(R.string.rust_engine_starling_not_installed_title)
                .setMessage(R.string.rust_engine_starling_not_installed_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.rust_engine_download_starling,
                        (dialog, which) -> Tools.openURL(activity, RELEASES_URL))
                .show();
    }
}
