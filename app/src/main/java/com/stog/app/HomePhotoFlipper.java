package com.stog.app;

import android.content.Context;
import android.util.AttributeSet;
import android.view.animation.AlphaAnimation;
import android.widget.ViewFlipper;

/** Keeps the banner's native timer, order and visibility lifecycle. */
public final class HomePhotoFlipper extends ViewFlipper {
    public HomePhotoFlipper(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    @Override public void showNext() {
        boolean animate = MainFragment.motionEnabled(getContext());
        // Children draw in index order. Keep the lower photo opaque, including on wraparound.
        boolean wrap = getDisplayedChild() + 1 == getChildCount();
        setInAnimation(animate ? fade(wrap ? 1f : 0f, 1f) : null);
        setOutAnimation(animate ? fade(1f, wrap ? 0f : 1f) : null);
        super.showNext();
    }

    private static AlphaAnimation fade(float from, float to) {
        AlphaAnimation fade = new AlphaAnimation(from, to);
        fade.setDuration(280);
        return fade;
    }
}
