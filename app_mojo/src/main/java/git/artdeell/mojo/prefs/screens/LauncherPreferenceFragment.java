package git.artdeell.mojo.prefs.screens;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.text.method.LinkMovementMethod;
import android.text.util.Linkify;
import android.widget.Toast;
import android.widget.TextView;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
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
        applySettingsListStyle();
    }

    private void applySettingsListStyle() {
        RecyclerView list = getListView();
        if (list == null) return;

        int horizontalInset = dp(list.getContext(), 16);
        list.setClipToPadding(false);
        list.setPadding(horizontalInset, dp(list.getContext(), 8),
                horizontalInset, dp(list.getContext(), 16));
        list.addItemDecoration(new SettingsListDecoration(list.getContext()));

        list.addOnChildAttachStateChangeListener(new RecyclerView.OnChildAttachStateChangeListener() {
            @Override
            public void onChildViewAttachedToWindow(@NonNull View child) {
                stylePreferenceIcon(child);
            }

            @Override
            public void onChildViewDetachedFromWindow(@NonNull View child) {
                // No listener or drawable resources are retained by an item view.
            }
        });

        for (int i = 0; i < list.getChildCount(); i++) {
            stylePreferenceIcon(list.getChildAt(i));
        }
    }

    private void stylePreferenceIcon(@NonNull View row) {
        ImageView icon = row.findViewById(android.R.id.icon);
        if (icon == null || icon.getDrawable() == null || icon.getVisibility() != View.VISIBLE) {
            return;
        }

        Context context = row.getContext();
        ViewGroup.LayoutParams params = icon.getLayoutParams();
        if (params != null) {
            int iconSize = dp(context, 26);
            if (params.width != iconSize || params.height != iconSize) {
                params.width = iconSize;
                params.height = iconSize;
                icon.setLayoutParams(params);
            }
        }
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        icon.setColorFilter(context.getResources().getColor(R.color.settings_icon_tint),
                PorterDuff.Mode.SRC_IN);
        icon.setAlpha(1f);
    }

    private static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    private static final class SettingsListDecoration extends RecyclerView.ItemDecoration {
        private final Paint dividerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int categoryTopGap;
        private final int categoryBottomGap;
        private final int dividerInset;
        private final int dividerHeight;

        SettingsListDecoration(Context context) {
            dividerPaint.setColor(context.getResources().getColor(R.color.settings_row_divider));
            categoryTopGap = dp(context, 18);
            categoryBottomGap = dp(context, 6);
            dividerInset = dp(context, 48);
            dividerHeight = dp(context, 1);
        }

        @SuppressLint("RestrictedApi")
        private Preference getPreference(RecyclerView parent, int position) {
            RecyclerView.Adapter<?> adapter = parent.getAdapter();
            if (!(adapter instanceof PreferenceGroupAdapter) || position < 0) return null;
            return ((PreferenceGroupAdapter) adapter).getItem(position);
        }

        @Override
        public void getItemOffsets(@NonNull android.graphics.Rect outRect, @NonNull View view,
                                   @NonNull RecyclerView parent, @NonNull RecyclerView.State state) {
            int position = parent.getChildAdapterPosition(view);
            Preference preference = getPreference(parent, position);
            if (preference instanceof PreferenceCategory) {
                outRect.set(0, categoryTopGap, 0, categoryBottomGap);
            } else {
                outRect.set(0, 0, 0, 0);
            }
        }

        @Override
        public void onDrawOver(@NonNull Canvas canvas, @NonNull RecyclerView parent,
                               @NonNull RecyclerView.State state) {
            super.onDrawOver(canvas, parent, state);
            for (int i = 0; i < parent.getChildCount(); i++) {
                View child = parent.getChildAt(i);
                int position = parent.getChildAdapterPosition(child);
                Preference preference = getPreference(parent, position);
                if (preference == null || preference instanceof PreferenceCategory
                        || preference instanceof BackButtonPreference) {
                    continue;
                }

                float left = Math.min(child.getRight(), child.getLeft() + dividerInset);
                float right = child.getRight();
                float bottom = child.getBottom();
                if (right > left) {
                    canvas.drawRect(left, bottom - dividerHeight, right, bottom, dividerPaint);
                }
            }
        }
    }

    @Override
    public void onCreatePreferences(Bundle b, String str) {
        mVisibilityUpdater = this::updateVisibility;
        addPreferencesFromResource(R.xml.pref_main);
        setupNotificationRequestPreference();
        setupCreditsPreference();
    }

    private void setupCreditsPreference() {
        requirePreference("credits").setOnPreferenceClickListener(preference -> {
            AlertDialog dialog = new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.preference_credits_title)
                    .setMessage(R.string.preference_credits_message)
                    .setPositiveButton(R.string.preference_credits_sunrise_link,
                            (dialogInterface, which) -> openCreditUrl(
                                    "https://github.com/sunrise-org/sunrise"))
                    .setNeutralButton(R.string.preference_credits_engine_license,
                            (dialogInterface, which) -> openCreditUrl(
                                    "https://github.com/starling-client/starling/blob/e8f7d1528fd3384287110e52b62f770e0bae0df6/LICENSE"))
                    .setNegativeButton(android.R.string.ok, null)
                    .create();
            dialog.show();
            TextView message = dialog.findViewById(android.R.id.message);
            if (message != null) {
                Linkify.addLinks(message, Linkify.WEB_URLS);
                message.setMovementMethod(LinkMovementMethod.getInstance());
            }
            return true;
        });
    }

    private void openCreditUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (android.content.ActivityNotFoundException error) {
            Toast.makeText(requireContext(), R.string.preference_credits_link_failed,
                    Toast.LENGTH_LONG).show();
        }
    }

    private void updateVisibility() {
        requirePreference("notification_permission_request").setVisible(
                !getLauncherActivity().checkForPermission(
                        33, Manifest.permission.POST_NOTIFICATIONS));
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
