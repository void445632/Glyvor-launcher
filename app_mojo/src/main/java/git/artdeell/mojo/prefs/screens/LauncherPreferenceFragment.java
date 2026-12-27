package git.artdeell.mojo.prefs.screens;


import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceGroupAdapter;
import androidx.recyclerview.widget.RecyclerView;
import git.artdeell.mojo.LauncherActivity;
import git.artdeell.mojo.R;
import git.artdeell.mojo.prefs.BackButtonPreference;
import git.artdeell.mojo.prefs.LauncherPreferences;




/**
 * Preference for the main screen, any sub-screen should inherit this class for consistent behavior,
 * overriding only onCreatePreferences
 */
public class LauncherPreferenceFragment extends PreferenceFragmentCompat implements SharedPreferences.OnSharedPreferenceChangeListener {
    protected Runnable mVisibilityUpdater = () -> {};

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        view.setBackgroundResource(R.drawable.bg_app);
        super.onViewCreated(view, savedInstanceState);
        applySettingsCardStyle();
    }

    private void applySettingsCardStyle() {
        RecyclerView list = getListView();
        if (list == null) return;

        list.setClipToPadding(false);
        list.setPadding(0, dp(list.getContext(), 8), 0, dp(list.getContext(), 16));
        list.addItemDecoration(new SettingsCardDecoration(list.getContext()));
        RecyclerView.OnChildAttachStateChangeListener iconStyler =
                new RecyclerView.OnChildAttachStateChangeListener() {
                    @Override
                    public void onChildViewAttachedToWindow(@NonNull View child) {
                        stylePreferenceIcon(child);
                    }

                    @Override
                    public void onChildViewDetachedFromWindow(@NonNull View child) {
                        // Nothing to release; all icon styling is view-local.
                    }
                };
        list.addOnChildAttachStateChangeListener(iconStyler);
        for (int i = 0; i < list.getChildCount(); i++) {
            stylePreferenceIcon(list.getChildAt(i));
        }
    }

    private void stylePreferenceIcon(@NonNull View row) {
        ImageView icon = (ImageView) row.findViewById(android.R.id.icon);
        if (icon == null || icon.getDrawable() == null || icon.getVisibility() != View.VISIBLE) {
            return;
        }

        Context context = row.getContext();
        View iconContainer = (View) icon.getParent();
        if (iconContainer != null) {
            GradientDrawable tile = new GradientDrawable();
            tile.setShape(GradientDrawable.RECTANGLE);
            tile.setColor(context.getResources().getColor(R.color.settings_icon_surface));
            tile.setCornerRadius(dp(context, 11));
            tile.setStroke(dp(context, 1),
                    context.getResources().getColor(R.color.settings_icon_outline));
            iconContainer.setBackground(tile);
            iconContainer.setPadding(dp(context, 8), dp(context, 8),
                    dp(context, 8), dp(context, 8));
            iconContainer.setMinimumWidth(dp(context, 44));
            iconContainer.setMinimumHeight(dp(context, 44));
        }

        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        icon.setColorFilter(context.getResources().getColor(R.color.settings_icon_tint),
                PorterDuff.Mode.SRC_IN);
        icon.setAlpha(1f);
    }

    private static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    private static final class SettingsCardDecoration extends RecyclerView.ItemDecoration {
        private final Paint surfacePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int horizontalGap;
        private final int verticalGap;
        private final float cornerRadius;

        SettingsCardDecoration(Context context) {
            surfacePaint.setColor(context.getResources().getColor(R.color.settings_card_surface));
            outlinePaint.setColor(context.getResources().getColor(R.color.settings_card_outline));
            outlinePaint.setStyle(Paint.Style.STROKE);
            outlinePaint.setStrokeWidth(dp(context, 1));
            horizontalGap = dp(context, 12);
            verticalGap = dp(context, 4);
            cornerRadius = dp(context, 14);
        }

        @SuppressLint("RestrictedApi")
        private boolean isCardPreference(RecyclerView parent, int position) {
            RecyclerView.Adapter<?> adapter = parent.getAdapter();
            if (!(adapter instanceof PreferenceGroupAdapter)) return false;

            Preference preference = ((PreferenceGroupAdapter) adapter).getItem(position);
            return preference != null
                    && !(preference instanceof PreferenceCategory)
                    && !(preference instanceof BackButtonPreference);
        }

        @Override
        public void getItemOffsets(@NonNull android.graphics.Rect outRect, @NonNull View view,
                                   @NonNull RecyclerView parent, @NonNull RecyclerView.State state) {
            int position = parent.getChildAdapterPosition(view);
            if (isCardPreference(parent, position)) {
                outRect.set(horizontalGap, verticalGap, horizontalGap, verticalGap);
            } else {
                RecyclerView.Adapter<?> adapter = parent.getAdapter();
                if (adapter instanceof PreferenceGroupAdapter && position >= 0) {
                    Preference item = ((PreferenceGroupAdapter) adapter).getItem(position);
                    if (item instanceof PreferenceCategory) {
                        outRect.set(0, dp(parent.getContext(), 14), 0, dp(parent.getContext(), 3));
                        return;
                    }
                }
                outRect.set(0, 0, 0, 0);
            }
        }

        @Override
        public void onDraw(@NonNull Canvas canvas, @NonNull RecyclerView parent,
                           @NonNull RecyclerView.State state) {
            super.onDraw(canvas, parent, state);
            for (int i = 0; i < parent.getChildCount(); i++) {
                View child = parent.getChildAt(i);
                int position = parent.getChildAdapterPosition(child);
                if (position == RecyclerView.NO_POSITION || !isCardPreference(parent, position)) {
                    continue;
                }

                android.graphics.RectF bounds = new android.graphics.RectF(
                        child.getLeft(), child.getTop(), child.getRight(), child.getBottom());
                canvas.drawRoundRect(bounds, cornerRadius, cornerRadius, surfacePaint);
                canvas.drawRoundRect(bounds, cornerRadius, cornerRadius, outlinePaint);
            }
        }
    }

    @Override
    public void onCreatePreferences(Bundle b, String str) {
        mVisibilityUpdater = this::updateVisibility;
        addPreferencesFromResource(R.xml.pref_main);
        setupNotificationRequestPreference();
        setupNavigationIndicators();
    }

    private void setupNavigationIndicators() {
        String[] navigationPreferences = {
                "video_screen_setting",
                "control_screen_setting",
                "java_screen_setting",
                "misc_screen_setting",
                "experimental_screen_setting"
        };

        for (String key : navigationPreferences) {
            requirePreference(key).setWidgetLayoutResource(R.layout.preference_navigation_chevron);
        }
    }

    private void updateVisibility(){
        requirePreference("notification_permission_request").setVisible(!getLauncherActivity().checkForPermission(33, Manifest.permission.POST_NOTIFICATIONS));
    }

    private void setupNotificationRequestPreference() {
        Preference mRequestNotificationPermissionPreference = requirePreference("notification_permission_request");
        Activity activity = getActivity();
        if(activity instanceof LauncherActivity) {
            mRequestNotificationPermissionPreference.setOnPreferenceClickListener(preference -> {
                ((LauncherActivity) activity).askForPermission(33, Manifest.permission.POST_NOTIFICATIONS);
                return true;
            });
        }else{
            mRequestNotificationPermissionPreference.setVisible(false);
        }
        updateVisibility();
    }

    @Override
    public void onResume() {
        super.onResume();
        SharedPreferences sharedPreferences = getPreferenceManager().getSharedPreferences();
        if(sharedPreferences != null) sharedPreferences.registerOnSharedPreferenceChangeListener(this);
        mVisibilityUpdater.run();
    }

    @Override
    public void onPause() {
        SharedPreferences sharedPreferences = getPreferenceManager().getSharedPreferences();
        if(sharedPreferences != null) sharedPreferences.unregisterOnSharedPreferenceChangeListener(this);
        super.onPause();
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences p, String s) {
        LauncherPreferences.loadPreferences(getContext());
    }

    protected Preference requirePreference(CharSequence key) {
        Preference preference = findPreference(key);
        if(preference != null) return preference;
        throw new IllegalStateException("Preference "+key+" is null");
    }
    @SuppressWarnings("unchecked")
    protected <T extends Preference> T requirePreference(CharSequence key, Class<T> preferenceClass) {
        Preference preference = requirePreference(key);
        if(preferenceClass.isInstance(preference)) return (T)preference;
        throw new IllegalStateException("Preference "+key+" is not an instance of "+preferenceClass.getSimpleName());
    }
    protected LauncherActivity getLauncherActivity(){
        return ((LauncherActivity) getActivity());
    }
}
