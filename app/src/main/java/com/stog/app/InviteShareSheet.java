package com.stog.app;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.fragment.app.Fragment;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.kakao.sdk.share.ShareClient;
import com.stog.app.databinding.SheetTripShareBinding;

public final class InviteShareSheet {
    private InviteShareSheet() {}

    /**
     * Shows the sheet for {@code link}. {@code tripToken} is set only for a trip invite, so the sender's own copied link is not
     * offered back as a "join this invite?" prompt. {@code body} 0 hides the explanation line. The caller keeps the returned
     * dialog and dismisses it in onDestroyView. The KakaoTalk row shows whenever the app key is set: an install check can miss
     * an installed KakaoTalk, and a failed share already falls back to the chooser.
     */
    public static BottomSheetDialog show(Fragment fragment, String link, @StringRes int title, @StringRes int body, @Nullable String tripToken) {
        Context context = fragment.requireContext();
        boolean kakao = !BuildConfig.KAKAO_NATIVE_APP_KEY.isEmpty();
        SheetTripShareBinding sheet = SheetTripShareBinding.inflate(fragment.getLayoutInflater());
        BottomSheetDialog dialog = new BottomSheetDialog(context);
        dialog.setContentView(sheet.getRoot());
        sheet.shareTitle.setText(title);
        if (body == 0) sheet.shareBody.setVisibility(View.GONE); else sheet.shareBody.setText(body);
        sheet.shareKakao.setVisibility(kakao ? View.VISIBLE : View.GONE);
        sheet.shareKakao.setOnClickListener(ignored -> { dialog.dismiss(); shareWithKakao(fragment, link); });
        sheet.shareCopy.setOnClickListener(ignored -> { dialog.dismiss(); copy(context, link, tripToken); });
        sheet.shareOther.setOnClickListener(ignored -> { dialog.dismiss(); shareWithChooser(fragment, link); });
        dialog.show();
        return dialog;
    }

    private static void copy(Context context, String link, @Nullable String tripToken) {
        ClipboardManager clipboard = context.getSystemService(ClipboardManager.class);
        if (clipboard == null) return;
        clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.app_name), link));
        if (tripToken != null) MainFragment.markInvitationOffered(context, tripToken);
        Toast.makeText(context, R.string.trip_share_copied, Toast.LENGTH_SHORT).show();
    }

    /**
     * KakaoTalk scrap of the invite page: the same buttonless preview card a pasted link gets (og image, title, domain),
     * sent straight to the friend picker. A feed template always carries a button, which the owner found too busy; the
     * page itself explains the invite once opened.
     */
    private static void shareWithKakao(Fragment fragment, String link) {
        ShareClient.getInstance().shareScrap(fragment.requireContext(), link, (result, error) -> {
            if (fragment.isAdded()) { if (result != null) fragment.startActivity(result.getIntent()); else shareWithChooser(fragment, link); }
            return kotlin.Unit.INSTANCE;
        });
    }

    private static void shareWithChooser(Fragment fragment, String link) {
        // Link only: KakaoTalk hides the bubble for a bare URL and shows just the preview card.
        Intent chooser = Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, link), fragment.getString(R.string.trip_share_chooser));
        if (android.os.Build.VERSION.SDK_INT >= 24)
            chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, new ComponentName[] {new ComponentName(fragment.requireContext(), ShareReceiverActivity.class)});
        fragment.startActivity(chooser);
    }
}
