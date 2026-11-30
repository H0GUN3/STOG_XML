package com.stog.app;

import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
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
    @Nullable private BottomSheetDialog sheet;
    @Nullable private SheetCommentsBinding sheetBinding;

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

    @Override public void more(Social.Post post) {
        new MaterialAlertDialogBuilder(owner.requireContext()).setTitle(R.string.post_delete_title).setMessage(R.string.post_delete_body)
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.post_delete, (dialog, which) -> social.deletePost(post.postId())).show();
    }

    private void renderComments(@Nullable SocialViewModel.CommentsState state) {
        if (state == null) { if (sheet != null) sheet.dismiss(); return; }
        if (sheet == null) {
            sheetBinding = SheetCommentsBinding.inflate(owner.getLayoutInflater());
            sheet = new BottomSheetDialog(owner.requireContext());
            sheet.setContentView(sheetBinding.getRoot());
            sheet.setOnDismissListener(ignored -> { sheet = null; sheetBinding = null; social.closeComments(); });
            sheetBinding.commentsSend.setOnClickListener(ignored -> {
                if (sheetBinding == null) return;
                social.addComment(String.valueOf(sheetBinding.commentsInput.getText()));
                sheetBinding.commentsInput.setText("");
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
            row.commentDelete.setVisibility(comment.canDelete() ? View.VISIBLE : View.GONE);
            row.commentDelete.setOnClickListener(ignored -> social.deleteComment(comment.commentId()));
            entries.addView(row.getRoot());
        }
    }

    void release() {
        if (sheet != null) { sheet.setOnDismissListener(null); sheet.dismiss(); sheet = null; sheetBinding = null; social.closeComments(); }
    }
}
