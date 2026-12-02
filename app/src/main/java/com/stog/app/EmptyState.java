package com.stog.app;

import android.view.View;

import com.stog.app.databinding.ViewEmptyStateBinding;

public final class EmptyState {
    private EmptyState() {}

    public static void show(ViewEmptyStateBinding view, int icon, int title, int body) {
        show(view, icon, title, body, 0, null);
    }

    public static void show(ViewEmptyStateBinding view, int icon, int title, int body, int action, View.OnClickListener onAction) {
        view.emptyIcon.setImageResource(icon);
        view.emptyTitle.setText(title);
        view.emptyBody.setText(body);
        view.emptyAction.setVisibility(action == 0 ? View.GONE : View.VISIBLE);
        if (action != 0) view.emptyAction.setText(action);
        view.emptyAction.setOnClickListener(onAction);
        view.getRoot().setVisibility(View.VISIBLE);
    }

    public static void hide(ViewEmptyStateBinding view) {
        view.getRoot().setVisibility(View.GONE);
    }
}
