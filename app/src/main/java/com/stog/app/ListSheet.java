package com.stog.app;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.DrawableRes;
import androidx.annotation.StringRes;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleEventObserver;
import androidx.lifecycle.LifecycleOwner;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.stog.app.databinding.SheetListBinding;

/**
 * A plain choice list as a bottom sheet: optional title, one icon-and-text row per item (same look as the account sheet). Tapping a row dismisses the sheet, then
 * reports the row index. The sheet dismisses itself when the owner's view is destroyed, so callers need no cleanup.
 */
public final class ListSheet {
    public interface Pick { void picked(int which); }

    private ListSheet() {}

    /** {@code title} 0 hides the title line; {@code icons} holds one drawable per item. */
    public static BottomSheetDialog show(Fragment owner, @StringRes int title, CharSequence[] items, @DrawableRes int[] icons, Pick pick) {
        LayoutInflater inflater = owner.getLayoutInflater();
        SheetListBinding sheet = SheetListBinding.inflate(inflater);
        BottomSheetDialog dialog = new BottomSheetDialog(owner.requireContext());
        dialog.setContentView(sheet.getRoot());
        if (title == 0) sheet.sheetListTitle.setVisibility(View.GONE); else sheet.sheetListTitle.setText(title);
        for (int index = 0; index < items.length; index++) {
            if (index > 0) {
                View separator = inflater.inflate(R.layout.item_sheet_separator, sheet.sheetListItems, false);
                ((ViewGroup.MarginLayoutParams) separator.getLayoutParams()).setMarginStart(owner.getResources().getDimensionPixelSize(R.dimen.avatar_size_small));
                sheet.sheetListItems.addView(separator);
            }
            MaterialButton row = (MaterialButton) inflater.inflate(R.layout.item_sheet_action, sheet.sheetListItems, false);
            row.setText(items[index]);
            row.setIconResource(icons[index]);
            int which = index;
            row.setOnClickListener(ignored -> { dialog.dismiss(); pick.picked(which); });
            sheet.sheetListItems.addView(row);
        }
        LifecycleOwner view = owner.getViewLifecycleOwner();
        LifecycleEventObserver dismissWithView = (source, event) -> { if (event == Lifecycle.Event.ON_DESTROY) dialog.dismiss(); };
        view.getLifecycle().addObserver(dismissWithView);
        dialog.setOnDismissListener(ignored -> view.getLifecycle().removeObserver(dismissWithView));
        AppWindowBars.show(dialog);
        return dialog;
    }
}
