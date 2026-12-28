package git.artdeell.mojo.prefs;

import android.app.ActivityManager;
import android.content.Context;
import android.util.AttributeSet;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.preference.Preference;

import com.kdt.mcgui.ProgressLayout;

import git.artdeell.mojo.MojoApplication;
import git.artdeell.mojo.R;
import git.artdeell.mojo.Tools;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Scans only Android's app cache locations. It deliberately never enters Minecraft's
 * game directory, the installed APK/native-library directory, Java runtimes, or Starling data.
 * Cleanup is always user-confirmed and is refused while launcher tasks are running.
 */
public final class StorageCleanerPreference extends Preference {
    private static final int MAX_FILES = 20000;
    private static final int MAX_DEPTH = 20;
    private static final long ONE_MEGABYTE = 1024L * 1024L;

    public StorageCleanerPreference(@NonNull Context context) {
        this(context, null);
    }

    public StorageCleanerPreference(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setSummary(R.string.storage_cleaner_summary);
        setPersistent(false);
    }

    @Override
    protected void onClick() {
        super.onClick();
        Context context = getContext();
        if (!ProgressLayout.ensureNoOngoingTasks(context)) return;
        if (isGameProcessRunning(context)) {
            Toast.makeText(context, R.string.storage_cleaner_game_running, Toast.LENGTH_LONG).show();
            return;
        }

        setEnabled(false);
        setSummary(R.string.storage_cleaner_scanning);
        MojoApplication.sExecutorService.execute(() -> {
            ScanResult result = scan(context);
            Tools.runOnUiThread(() -> {
                setEnabled(true);
                setSummary(R.string.storage_cleaner_summary);
                if (result.files.isEmpty()) {
                    Toast.makeText(context, R.string.storage_cleaner_none, Toast.LENGTH_LONG).show();
                    return;
                }
                showConfirmation(context, result);
            });
        });
    }

    private void showConfirmation(Context context, ScanResult result) {
        String size = formatSize(result.bytes);
        String message = context.getString(
                R.string.storage_cleaner_confirm,
                result.files.size(),
                size
        );
        new AlertDialog.Builder(context)
                .setTitle(R.string.storage_cleaner_title)
                .setMessage(message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.storage_cleaner_action, (dialog, which) ->
                        cleanInBackground(context, result))
                .show();
    }

    private void cleanInBackground(Context context, ScanResult result) {
        if (!ProgressLayout.ensureNoOngoingTasks(context)) return;
        if (isGameProcessRunning(context)) {
            Toast.makeText(context, R.string.storage_cleaner_game_running, Toast.LENGTH_LONG).show();
            return;
        }
        setEnabled(false);
        MojoApplication.sExecutorService.execute(() -> {
            int removed = 0;
            int failed = 0;
            long freed = 0L;

            for (File file : result.files) {
                try {
                    File canonical = file.getCanonicalFile();
                    if (!file.getAbsoluteFile().equals(canonical.getAbsoluteFile())
                            || !isInsideAnyRoot(file, result.roots) || !file.isFile()) continue;
                    long length = file.length();
                    if (file.delete()) {
                        removed++;
                        freed += Math.max(0L, length);
                    } else {
                        failed++;
                    }
                } catch (IOException | SecurityException error) {
                    failed++;
                }
            }

            for (File root : result.roots) {
                removeEmptyDirectories(root, root, 0);
            }

            final int removedCount = removed;
            final int failedCount = failed;
            final long freedBytes = freed;
            Tools.runOnUiThread(() -> {
                setEnabled(true);
                if (failedCount == 0) {
                    Toast.makeText(context, context.getString(
                            R.string.storage_cleaner_complete,
                            removedCount,
                            formatSize(freedBytes)
                    ), Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(context, context.getString(
                            R.string.storage_cleaner_partial,
                            removedCount,
                            failedCount,
                            formatSize(freedBytes)
                    ), Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private static boolean isGameProcessRunning(Context context) {
        ActivityManager manager = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (manager == null) return false;
        List<ActivityManager.RunningAppProcessInfo> processes = manager.getRunningAppProcesses();
        if (processes == null) return false;
        String packageName = context.getPackageName();
        for (ActivityManager.RunningAppProcessInfo process : processes) {
            String name = process.processName;
            if ((packageName + ":game").equals(name)
                    || (packageName + ":starling").equals(name)
                    || (packageName + ":starling_launcher").equals(name)
                    || (packageName + ":starling_documents").equals(name)
                    || (packageName + ":starling_diagnostics").equals(name)) {
                return true;
            }
        }
        return false;
    }

    private static ScanResult scan(Context context) {
        List<File> roots = new ArrayList<>();
        addRoot(roots, context.getCacheDir());
        addRoot(roots, context.getCodeCacheDir());
        addRoot(roots, context.getExternalCacheDir());

        ScanResult result = new ScanResult(roots);
        Set<String> visitedDirectories = new HashSet<>();
        Set<String> visitedFiles = new HashSet<>();

        for (File root : roots) {
            if (Thread.currentThread().isInterrupted()) break;
            try {
                scanDirectory(root, root, result, visitedDirectories, visitedFiles, 0);
            } catch (IOException | SecurityException ignored) {
                // An inaccessible cache folder is skipped; the rest can still be inspected.
            }
        }
        return result;
    }

    private static void addRoot(List<File> roots, File root) {
        if (root == null) return;
        try {
            File canonical = root.getCanonicalFile();
            if (canonical.isDirectory() && !roots.contains(canonical)) roots.add(canonical);
        } catch (IOException | SecurityException ignored) {
            // Ignore unavailable cache roots.
        }
    }

    private static void scanDirectory(
            File root,
            File directory,
            ScanResult result,
            Set<String> visitedDirectories,
            Set<String> visitedFiles,
            int depth
    ) throws IOException {
        if (depth > MAX_DEPTH || result.files.size() >= MAX_FILES
                || Thread.currentThread().isInterrupted()) return;

        File canonicalDirectory = directory.getCanonicalFile();
        if (!isChildOrSame(canonicalDirectory, root)) return;
        String directoryKey = canonicalDirectory.getPath();
        if (!visitedDirectories.add(directoryKey)) return;

        File[] children = directory.listFiles();
        if (children == null) return;

        for (File child : children) {
            if (result.files.size() >= MAX_FILES
                    || Thread.currentThread().isInterrupted()) return;
            try {
                File canonical = child.getCanonicalFile();
                // Do not follow symbolic links, even when they point back inside the cache.
                if (!child.getAbsoluteFile().equals(canonical.getAbsoluteFile())) continue;
                if (!isChildOrSame(canonical, root)) continue;

                if (child.isDirectory()) {
                    scanDirectory(root, child, result, visitedDirectories, visitedFiles, depth + 1);
                } else if (child.isFile() && visitedFiles.add(canonical.getPath())) {
                    result.files.add(child);
                    result.bytes += Math.max(0L, child.length());
                }
            } catch (IOException | SecurityException ignored) {
                // Skip a broken link or unreadable cache entry.
            }
        }
    }

    private static boolean isInsideAnyRoot(File file, List<File> roots) throws IOException {
        File canonical = file.getCanonicalFile();
        for (File root : roots) {
            if (isChildOrSame(canonical, root) && !canonical.equals(root)) return true;
        }
        return false;
    }

    private static boolean isChildOrSame(File file, File root) throws IOException {
        String rootPath = root.getCanonicalPath();
        String filePath = file.getCanonicalPath();
        return filePath.equals(rootPath)
                || filePath.startsWith(rootPath + File.separator);
    }

    private static void removeEmptyDirectories(File root, File directory, int depth) {
        if (depth > MAX_DEPTH) return;
        File[] children = directory.listFiles();
        if (children != null) {
            for (File child : children) {
                if (!child.isDirectory()) continue;
                try {
                    File canonical = child.getCanonicalFile();
                    if (!child.getAbsoluteFile().equals(canonical.getAbsoluteFile())
                            || !isChildOrSame(canonical, root)) continue;
                    removeEmptyDirectories(root, child, depth + 1);
                } catch (IOException | SecurityException ignored) {
                    // Leave uncertain paths untouched.
                }
            }
        }
        if (!directory.equals(root)) {
            File[] remaining = directory.listFiles();
            if (remaining != null && remaining.length == 0) {
                // Only the empty directory is removed; never its parent/root.
                //noinspection ResultOfMethodCallIgnored
                directory.delete();
            }
        }
    }

    private static String formatSize(long bytes) {
        if (bytes >= ONE_MEGABYTE) {
            return String.format(Locale.getDefault(), "%.2f MB", bytes / (double) ONE_MEGABYTE);
        }
        return String.format(Locale.getDefault(), "%.0f KB", bytes / 1024.0d);
    }

    private static final class ScanResult {
        final List<File> roots;
        final List<File> files = new ArrayList<>();
        long bytes;

        ScanResult(List<File> roots) {
            this.roots = roots;
        }
    }
}
