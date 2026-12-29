package com.fongmi.android.tv.ui.custom;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.util.AttributeSet;
import android.view.ViewGroup;

import androidx.annotation.Nullable;

/**
 * Minimal two-page horizontal container for the player detail/chat panel. Pages are switched
 * programmatically from the tab bar only; there is deliberately no left/right swipe gesture.
 */
public class PartyPagerLayout extends ViewGroup {

    private int offset;
    private ValueAnimator animator;

    public PartyPagerLayout(Context context) {
        this(context, null);
    }

    public PartyPagerLayout(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    public void setCurrentPage(int page, boolean smooth) {
        int width = getWidth();
        if (width == 0) return;
        int target = page == 1 ? -width : 0;
        if (offset == target) {
            applyOffset();
        } else if (smooth) {
            animateTo(target);
        } else {
            offset = target;
            applyOffset();
        }
    }

    private void animateTo(int target) {
        cancelAnimation();
        animator = ValueAnimator.ofInt(offset, target);
        animator.setDuration(220);
        animator.addUpdateListener(animation -> {
            offset = (int) animation.getAnimatedValue();
            applyOffset();
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                animator = null;
            }
        });
        animator.start();
    }

    private void cancelAnimation() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
    }

    private void applyOffset() {
        if (getChildCount() < 2) return;
        getChildAt(0).setTranslationX(offset);
        getChildAt(1).setTranslationX(offset + getWidth());
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        int height = MeasureSpec.getSize(heightMeasureSpec);
        for (int i = 0; i < getChildCount(); i++) {
            getChildAt(i).measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
        }
        setMeasuredDimension(width, height);
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int width = right - left;
        int height = bottom - top;
        for (int i = 0; i < getChildCount(); i++) {
            getChildAt(i).layout(0, 0, width, height);
        }
        applyOffset();
    }
}
