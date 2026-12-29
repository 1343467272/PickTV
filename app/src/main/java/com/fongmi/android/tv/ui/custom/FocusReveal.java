package com.fongmi.android.tv.ui.custom;

import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.ScrollView;

import androidx.core.widget.NestedScrollView;

/**
 * Keeps the D-pad focus visible inside scrollable dialogs.
 *
 * <p>Touch screens scroll because the finger drags the content; a remote only moves focus, and a
 * focused row below the fold stays invisible unless something scrolls it in. This installs one
 * global focus listener per dialog root and asks the enclosing scroll container to reveal the
 * focused child.</p>
 *
 * <p>Only views inside a {@link ScrollView} or {@link NestedScrollView} are handled: list-backed
 * panels already scroll themselves, and scrolling them twice fights the list's own logic.</p>
 */
public final class FocusReveal {

    private FocusReveal() {
    }

    public static void install(View root) {
        if (root == null) return;
        root.getViewTreeObserver().addOnGlobalFocusChangeListener((oldFocus, newFocus) -> reveal(newFocus));
    }

    private static void reveal(View view) {
        if (view == null || view.getWidth() == 0 || view.getHeight() == 0) return;
        if (!insideScrollContainer(view)) return;
        view.requestRectangleOnScreen(new Rect(0, 0, view.getWidth(), view.getHeight()), true);
    }

    private static boolean insideScrollContainer(View view) {
        ViewParent parent = view.getParent();
        while (parent instanceof ViewGroup group) {
            if (parent instanceof NestedScrollView || parent instanceof ScrollView) return true;
            parent = group.getParent();
        }
        return false;
    }
}
