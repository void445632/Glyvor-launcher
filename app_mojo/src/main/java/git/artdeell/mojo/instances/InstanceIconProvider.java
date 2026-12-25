package git.artdeell.mojo.instances;

import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.res.ResourcesCompat;

import git.artdeell.mojo.MojoApplication;
import git.artdeell.mojo.R;
import git.artdeell.mojo.Tools;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Supplies profile icons while avoiding disk I/O and bitmap decoding during list binding.
 */
public final class InstanceIconProvider {
    public static final String FALLBACK_ICON_NAME = "default";
    private static final String TAG = "InstanceIconProvider";
    private static final Object CACHE_LOCK = new Object();

    // Weak keys prevent removed profiles from being retained solely by their cached icons.
    private static final Map<DisplayInstance, Drawable> sIconCache = new WeakHashMap<>();
    private static final Map<String, Drawable> sStaticIconCache = new HashMap<>();
    private static final Map<DisplayInstance, List<Runnable>> sPendingLoads = new WeakHashMap<>();
    private static final Set<DisplayInstance> sFailedLoads = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Map<DisplayInstance, Integer> sGenerations = new WeakHashMap<>();
    private static final Map<String, Integer> sStaticIcons = new HashMap<>();

    static {
        sStaticIcons.put("default", R.drawable.ic_mojo_full);
        sStaticIcons.put("fabric", R.drawable.ic_fabric);
        sStaticIcons.put("quilt", R.drawable.ic_quilt);
        sStaticIcons.put("forge", R.drawable.ic_forge);
        sStaticIcons.put("neoforge", R.drawable.ic_neoforge);
    }

    private InstanceIconProvider() {
    }

    /**
     * Synchronous icon lookup for places where blocking is intentional (for example, an
     * editor preview). Launcher list adapters should use fetchIconAsync instead.
     */
    public static @NonNull Drawable fetchIcon(Resources resources, @NonNull DisplayInstance instance) {
        synchronized (CACHE_LOCK) {
            Drawable cachedIcon = sIconCache.get(instance);
            if (cachedIcon != null) return cachedIcon;
        }

        Drawable instanceIcon = decodeInstanceIcon(resources, instance.getInstanceIconLocation());
        if (instanceIcon != null) {
            synchronized (CACHE_LOCK) {
                sIconCache.put(instance, instanceIcon);
            }
            return instanceIcon;
        }
        return fetchStaticIcon(resources, instance.icon);
    }

    /** Non-blocking lookup used by callbacks after an asynchronous icon request completes. */
    public static @NonNull Drawable fetchCachedIcon(Resources resources, @NonNull DisplayInstance instance) {
        synchronized (CACHE_LOCK) {
            Drawable cachedIcon = sIconCache.get(instance);
            if (cachedIcon != null) return cachedIcon;
        }
        return fetchStaticIcon(resources, instance.icon);
    }

    /**
     * Returns a cached or static icon immediately, then loads a custom profile icon on the
     * shared background executor. Listeners run on the main thread after the cache is updated.
     */
    public static @NonNull Drawable fetchIconAsync(
            Resources resources,
            @NonNull DisplayInstance instance,
            @Nullable Runnable onLoaded
    ) {
        final File iconLocation = instance.getInstanceIconLocation();
        final int generation;
        synchronized (CACHE_LOCK) {
            Drawable cachedIcon = sIconCache.get(instance);
            if (cachedIcon != null) return cachedIcon;
            if (sFailedLoads.contains(instance)) return fetchStaticIcon(resources, instance.icon);

            if (!iconLocation.isFile() || !iconLocation.canRead()) {
                return fetchStaticIcon(resources, instance.icon);
            }

            List<Runnable> callbacks = sPendingLoads.get(instance);
            if (callbacks != null) {
                if (onLoaded != null) callbacks.add(onLoaded);
                return fetchStaticIcon(resources, instance.icon);
            }

            callbacks = new ArrayList<>();
            if (onLoaded != null) callbacks.add(onLoaded);
            sPendingLoads.put(instance, callbacks);
            Integer currentGeneration = sGenerations.get(instance);
            generation = currentGeneration == null ? 0 : currentGeneration;
        }

        try {
            MojoApplication.sExecutorService.execute(() -> {
                Drawable loadedIcon = decodeInstanceIcon(resources, iconLocation);
                final Drawable result = loadedIcon;
                Tools.runOnUiThread(() -> {
                    List<Runnable> callbacks;
                    synchronized (CACHE_LOCK) {
                        Integer currentGeneration = sGenerations.get(instance);
                        int value = currentGeneration == null ? 0 : currentGeneration;
                        if (value != generation) return;
                        callbacks = sPendingLoads.remove(instance);
                        if (result != null) sIconCache.put(instance, result);
                        else sFailedLoads.add(instance);
                    }
                    if (callbacks != null) {
                        for (Runnable callback : callbacks) callback.run();
                    }
                });
            });
        } catch (RuntimeException e) {
            synchronized (CACHE_LOCK) {
                sPendingLoads.remove(instance);
            }
            Log.w(TAG, "Unable to schedule profile icon decoding", e);
        }

        return fetchStaticIcon(resources, instance.icon);
    }

    /**
     * Drop the cached icon and invalidate any in-flight decode so an old image cannot overwrite
     * a newly selected profile icon.
     */
    public static void dropIcon(@NonNull Instance key) {
        synchronized (CACHE_LOCK) {
            sIconCache.remove(key);
            sPendingLoads.remove(key);
            sFailedLoads.remove(key);
            Integer generation = sGenerations.get(key);
            sGenerations.put(key, generation == null ? 1 : generation + 1);
        }
    }

    private static Drawable decodeInstanceIcon(Resources resources, File iconLocation) {
        try {
            if (!iconLocation.isFile() || !iconLocation.canRead()) return null;

            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(iconLocation.getAbsolutePath(), bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

            // Profile icons render at 36dp. Decode at up to 2x that size to limit bitmap memory.
            int targetSize = Math.max(1, resources.getDimensionPixelSize(R.dimen._36sdp) * 2);
            int sampleSize = 1;
            int largestDimension = Math.max(bounds.outWidth, bounds.outHeight);
            while (largestDimension / (sampleSize * 2) >= targetSize) {
                sampleSize *= 2;
            }

            BitmapFactory.Options decodeOptions = new BitmapFactory.Options();
            decodeOptions.inSampleSize = sampleSize;
            Bitmap bitmap = BitmapFactory.decodeFile(iconLocation.getAbsolutePath(), decodeOptions);
            if (bitmap == null) return null;
            return new BitmapDrawable(resources, bitmap);
        } catch (RuntimeException | OutOfMemoryError e) {
            Log.w(TAG, "Failed to decode profile icon: " + iconLocation, e);
            return null;
        }
    }

    private static @NonNull Drawable fetchStaticIcon(Resources resources, @Nullable String icon) {
        synchronized (CACHE_LOCK) {
            Drawable staticIcon = sStaticIconCache.get(icon);
            if (staticIcon == null) {
                if (icon != null) staticIcon = getStaticIcon(resources, icon);
                if (staticIcon == null) staticIcon = fetchFallbackIconLocked(resources);
                sStaticIconCache.put(icon, staticIcon);
            }
            return staticIcon;
        }
    }

    private static @NonNull Drawable fetchFallbackIconLocked(Resources resources) {
        Drawable fallbackIcon = sStaticIconCache.get(FALLBACK_ICON_NAME);
        if (fallbackIcon == null) {
            fallbackIcon = getStaticIcon(resources, FALLBACK_ICON_NAME);
            if (fallbackIcon == null) {
                throw new IllegalStateException("Default profile icon resource is missing");
            }
            sStaticIconCache.put(FALLBACK_ICON_NAME, fallbackIcon);
        }
        return fallbackIcon;
    }

    private static Drawable getStaticIcon(Resources resources, @NonNull String icon) {
        Integer staticIconResource = sStaticIcons.get(icon);
        if (staticIconResource == null) return null;
        return ResourcesCompat.getDrawable(resources, staticIconResource, null);
    }

    /** Check whether the icon under the specified name is a static icon available here. */
    public static boolean hasStaticIcon(String name) {
        return sStaticIcons.containsKey(name);
    }
}
