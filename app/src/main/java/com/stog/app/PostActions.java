package com.stog.app;

import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.stog.app.databinding.DialogPostEditBinding;
import com.stog.app.databinding.ItemCommentBinding;
import com.stog.app.databinding.SheetCommentsBinding;
import com.stog.app.social.Social;
import com.stog.app.social.SocialViewModel;

/**
 * Post actions shared by the discover feed and post lists: likes, the comment sheet, place and profile navigation and deleting
 * one's own post. Holds views of one fragment view lifecycle only; the owner calls {@link #release()} from onDestroyView.
 */
final class PostActions implements PostAdapter.Actions {
    private final Fragment owner;
    private final SocialViewModel social;
    /** How long the keyboard takes to finish resizing the sheet before the comment list scrolls to its end. */
    private static final long KEYBOARD_SETTLE_MILLIS = 250;
    @Nullable private BottomSheetDialog sheet;
    @Nullable private SheetCommentsBinding sheetBinding;
    private boolean scrollToNewest;

    PostActions(Fragment owner, SocialViewModel social) {
        this.owner = owner;
        this.social = social;
        social.comments().observe(owner.getViewLifecycleOwner(), this::renderComments);
    }

    private MainFragment main() { return (MainFragment) owner.requireParentFragment(); }

    @Override public void like(Social.Post post) { social.toggleLike(post); }
    @Override public void comments(Social.Post post) { social.openComments(post.postId()); }
    @Override public void place(String placeId) { if (placeId != null) main().openPlace(placeId); }
    @Override public void location(double latitude, double longitude) { main().openPhotoLocation(latitude, longitude); }
    @Override public void profile(String userId) { main().openProfile(userId); }

    /** My post: edit or delete. Someone else's: report the post or block its author. */
    @Override public void more(Social.Post post) {
        SocialViewModel.ProfileState me = social.profile(SocialViewModel.ME).getValue();
        boolean mine = me != null && me.profile() != null && me.profile().userId().equals(post.author().userId());
        String[] items = mine ? new String[] {owner.getString(R.string.post_edit), owner.getString(R.string.post_delete)}
            : new String[] {owner.getString(R.string.post_report), owner.getString(R.string.user_block)};
        int[] icons = mine ? new int[] {R.drawable.profile_edit, R.drawable.adetail_trash} : new int[] {R.drawable.ic_flag_24, R.drawable.ic_block_24};
        ListSheet.show(owner, 0, items, icons, which -> {
            if (mine) { if (which == 0) edit(post); else confirmDelete(post); }
            else if (which == 0) report(post);
            else block(post.author());
        });
    }

    private void edit(Social.Post post) {
        DialogPostEditBinding view = DialogPostEditBinding.inflate(owner.getLayoutInflater());
        view.editCaption.setText(post.caption());
        AppWindowBars.show(new MaterialAlertDialogBuilder(owner.requireContext()).setTitle(R.string.post_edit_title).setView(view.getRoot())
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.post_edit_save, (dialog, which) -> social.editPost(post.postId(), String.valueOf(view.editCaption.getText()),
                saved -> notify(saved ? R.string.post_edit_saved : R.string.post_edit_failed))).create());
    }

    private void confirmDelete(Social.Post post) {
        AppWindowBars.show(new MaterialAlertDialogBuilder(owner.requireContext()).setTitle(R.string.post_delete_title)
            .setMessage("DAILY".equals(post.kind()) ? R.string.post_delete_body_daily : R.string.post_delete_body)
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.post_delete, (dialog, which) -> social.deletePost(post.postId())).create());
    }

    private static final String[] REPORT_REASONS = {"SPAM", "ABUSE", "INAPPROPRIATE", "OTHER"};

    private void report(Social.Post post) {
        String[] labels = owner.getResources().getStringArray(R.array.post_report_reasons);
        AppWindowBars.show(new MaterialAlertDialogBuilder(owner.requireContext()).setTitle(R.string.post_report_title)
            .setItems(labels, (dialog, which) -> social.reportPost(post.postId(), REPORT_REASONS[which],
                sent -> notify(sent ? R.string.post_report_done : R.string.post_report_failed)))
            .setNegativeButton(R.string.cancel, null).create());
    }

    private void block(Social.User user) {
        AppWindowBars.show(new MaterialAlertDialogBuilder(owner.requireContext()).setTitle(owner.getString(R.string.user_block_title, user.displayName()))
            .setMessage(R.string.user_block_body).setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.user_block, (dialog, which) -> social.setBlocked(user.userId(), true,
                done -> notify(done ? R.string.user_block_done : R.string.user_block_failed))).create());
    }

    private void notify(int message) {
        android.widget.Toast.makeText(owner.requireContext().getApplicationContext(), message, android.widget.Toast.LENGTH_SHORT).show();
    }

    private void renderComments(@Nullable SocialViewModel.CommentsState state) {
        if (state == null) { if (sheet != null) sheet.dismiss(); return; }
        if (sheet == null) {
            sheetBinding = SheetCommentsBinding.inflate(owner.getLayoutInflater());
            sheet = new BottomSheetDialog(owner.requireContext());
            sheet.setContentView(sheetBinding.getRoot());
            // The keyboard must push the input up instead of covering it: open fully, resize with the keyboard, and keep the newest
            // comment in view while typing.
            sheet.getBehavior().setState(com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED);
            sheet.getBehavior().setSkipCollapsed(true);
            if (sheet.getWindow() != null) sheet.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            SheetCommentsBinding opened = sheetBinding;
            opened.commentsInput.setOnFocusChangeListener((input, focused) -> {
                if (focused) opened.commentsScroll.postDelayed(() -> opened.commentsScroll.fullScroll(View.FOCUS_DOWN), KEYBOARD_SETTLE_MILLIS);
            });
            sheet.setOnDismissListener(ignored -> { sheet = null; sheetBinding = null; social.closeComments(); });
            sheetBinding.commentsSend.setOnClickListener(ignored -> {
                if (sheetBinding == null) return;
                String body = String.valueOf(sheetBinding.commentsInput.getText());
                sheetBinding.commentsSend.setEnabled(false);
                social.addComment(body, sent -> {
                    if (sheetBinding == null) return;
                    sheetBinding.commentsSend.setEnabled(true);
                    if (!sent) { notify(R.string.comment_send_failed); return; }
                    if (body.equals(String.valueOf(sheetBinding.commentsInput.getText()))) sheetBinding.commentsInput.setText("");
                    scrollToNewest = true;
                });
            });
            sheet.show();
        }
        SheetCommentsBinding view = sheetBinding;
        if (view == null) return;
        LinearLayout entries = view.commentsEntries;
        entries.removeAllViews();
        TextView status = view.commentsStatus;
        status.setText(switch (state.kind()) {
            case LOADING -> owner.getString(R.string.comments_loading);
            case ERROR, AUTH_ENDED -> owner.getString(R.string.comments_error);
            case CONTENT -> state.comments().isEmpty() ? owner.getString(R.string.comments_empty) : "";
        });
        for (Social.Comment comment : state.comments()) {
            ItemCommentBinding row = ItemCommentBinding.inflate(owner.getLayoutInflater(), entries, false);
            PostAdapter.bindAvatar(social.api(), row.commentAvatar, comment.author());
            row.commentAuthor.setText(comment.author().displayName());
            row.commentAuthor.setOnClickListener(ignored -> { if (sheet != null) sheet.dismiss(); profile(comment.author().userId()); });
            row.commentBody.setText(comment.body());
            row.commentTime.setText(relativeTime(comment.createdAt()));
            row.commentDelete.setVisibility(comment.canDelete() ? View.VISIBLE : View.GONE);
            row.commentDelete.setOnClickListener(ignored -> confirmDelete(comment));
            entries.addView(row.getRoot());
        }
        if (scrollToNewest && state.kind() == SocialViewModel.Kind.CONTENT) {
            scrollToNewest = false;
            view.commentsScroll.post(() -> view.commentsScroll.fullScroll(View.FOCUS_DOWN));
        }
    }

    private void confirmDelete(Social.Comment comment) {
        AppWindowBars.show(new MaterialAlertDialogBuilder(owner.requireContext()).setTitle(R.string.comment_delete_title)
            .setMessage(R.string.comment_delete_body).setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.comment_delete, (dialog, which) -> social.deleteComment(comment.commentId(),
                done -> { if (!done) notify(R.string.comment_delete_failed); })).create());
    }

    private static CharSequence relativeTime(String createdAt) {
        try {
            return android.text.format.DateUtils.getRelativeTimeSpanString(java.time.Instant.parse(createdAt).toEpochMilli(),
                System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS);
        } catch (RuntimeException malformed) { return ""; }
    }

    void release() {
        if (sheet != null) { sheet.setOnDismissListener(null); sheet.dismiss(); sheet = null; sheetBinding = null; social.closeComments(); }
    }
}
