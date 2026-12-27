package com.kdt.mcgui;

import android.content.Context;
import android.content.res.Resources;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import git.artdeell.mojo.R;

import fr.spse.extended_view.ExtendedButton;

public class LauncherMenuButton extends ExtendedButton {

    public LauncherMenuButton(@NonNull Context context) {
        super(context);
        setSettings();
    }

    public LauncherMenuButton(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setSettings();
    }

    /** Set compact settings for the two-column launcher menu grid. */
    private void setSettings() {
        Resources resources = getContext().getResources();

        int horizontalInset = resources.getDimensionPixelSize(R.dimen._14sdp);
        int drawableGap = resources.getDimensionPixelSize(R.dimen._12sdp);

        setCompoundDrawablePadding(drawableGap);
        setPaddingRelative(horizontalInset, 0, horizontalInset, 0);
        setGravity(Gravity.CENTER_VERTICAL);

        setTextSize(
                TypedValue.COMPLEX_UNIT_PX,
                resources.getDimensionPixelSize(R.dimen._12ssp)
        );

        int[] sizes = getExtendedViewData().getSizeCompounds();
        sizes[0] = resources.getDimensionPixelSize(R.dimen._26sdp);
        getExtendedViewData().setSizeCompounds(sizes);
        postProcessDrawables();
    }
}
