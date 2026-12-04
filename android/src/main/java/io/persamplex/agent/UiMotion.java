package io.persamplex.agent;

import android.animation.ValueAnimator;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/** Small, hardware-accelerated transitions; respect the system animation setting. */
final class UiMotion {
    private UiMotion(){}
    static Drawable ripple(Drawable content,int tint){
        return new RippleDrawable(ColorStateList.valueOf(tint),content,null);
    }
    static void enter(View view){
        if(!ValueAnimator.areAnimatorsEnabled())return;
        view.animate().cancel();
        view.setAlpha(.72f);
        view.setTranslationY(6*view.getResources().getDisplayMetrics().density);
        view.animate().alpha(1f).translationY(0).setDuration(150)
            .setInterpolator(new DecelerateInterpolator()).start();
    }
}
