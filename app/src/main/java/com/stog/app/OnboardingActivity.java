package com.stog.app;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;

import com.stog.app.databinding.ActivityOnboardingBinding;
import com.stog.app.databinding.ItemOnboardingPageBinding;

/**
 * First-launch walkthrough: why STOG exists, then three pages that show the real app in a phone frame with one highlight
 * popping over it. It opens over the main screen, so a launch from an invite link is still waiting underneath when it closes.
 */
public final class OnboardingActivity extends AppCompatActivity {
    private static final String PREFS = "onboarding";
    private static final String SEEN = "seen_v1";

    static void showOnce(Context context) {
        if (context.getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(SEEN, false)) return;
        context.startActivity(new Intent(context, OnboardingActivity.class));
    }

    /** One page: either the story drawing or a phone showing a screenshot (or the drawn post), plus an optional callout. */
    private record Page(int title, int body, int story, int screen, int phoneArt, int[] labels,
                        int calloutIcon, int calloutTitle, int calloutBody, int calloutGravity, int calloutTopDp, long calloutDelay) {}
    private static final int NONE = 0;
    private static final Page[] PAGES = {
        new Page(R.string.onboarding_story_title, R.string.onboarding_story_body, OnboardingArt.STORY, NONE, NONE,
            new int[] {R.string.onboarding_story_chat, R.string.onboarding_story_map, R.string.onboarding_story_sheet, R.string.onboarding_story_stog,
                R.string.onboarding_step_find, R.string.onboarding_step_save, R.string.onboarding_step_plan, R.string.onboarding_step_record},
            NONE, NONE, NONE, Gravity.START, 0, 0),
        new Page(R.string.onboarding_trip_title, R.string.onboarding_trip_body, NONE, R.drawable.onboarding_screen_trip, NONE, new int[0],
            R.drawable.ahome_pin_fill, R.string.onboarding_trip_callout_title, R.string.onboarding_trip_callout_body, Gravity.END, 132, 650),
        new Page(R.string.onboarding_link_title, R.string.onboarding_link_body, NONE, NONE, OnboardingArt.POST,
            new int[] {R.string.onboarding_link_account, R.string.onboarding_link_where, R.string.onboarding_link_caption,
                R.string.onboarding_link_share, R.string.onboarding_story_stog},
            R.drawable.ic_link_24, R.string.onboarding_link_callout_title, R.string.onboarding_link_callout_body, Gravity.START, 96, 2700),
        new Page(R.string.onboarding_cell_title, R.string.onboarding_cell_body, NONE, R.drawable.onboarding_screen_map, NONE, new int[0],
            R.drawable.ahome_cell_fill, R.string.onboarding_cell_callout_title, R.string.onboarding_cell_callout_body, Gravity.START, 176, 650),
    };

    private ActivityOnboardingBinding binding;
    private final ItemOnboardingPageBinding[] pages = new ItemOnboardingPageBinding[PAGES.length];

    @Override protected void onCreate(Bundle savedInstanceState) {
        MainActivity.lockPortraitOnPhones(this);
        super.onCreate(savedInstanceState);
        binding = ActivityOnboardingBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(SEEN, true).apply();
        binding.onboardingPages.setAdapter(new PageAdapter());
        binding.onboardingPages.setOffscreenPageLimit(1);
        binding.onboardingPages.setPageTransformer((page, position) -> {
            View copy = page.findViewById(R.id.onboarding_copy);
            if (copy != null) copy.setTranslationX(position * page.getWidth() * 0.35f);
        });
        int size = getResources().getDimensionPixelSize(R.dimen.onboarding_dot_size);
        for (int index = 0; index < PAGES.length; index++) {
            View dot = new View(this);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(size, size);
            params.setMarginStart(size / 2); params.setMarginEnd(size / 2);
            dot.setBackgroundResource(R.drawable.onboarding_dot);
            binding.onboardingDots.addView(dot, params);
        }
        binding.onboardingPages.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override public void onPageSelected(int position) { render(position); }
        });
        binding.onboardingSkip.setOnClickListener(ignored -> finish());
        binding.onboardingNext.setOnClickListener(ignored -> {
            int page = binding.onboardingPages.getCurrentItem();
            if (page == PAGES.length - 1) finish(); else binding.onboardingPages.setCurrentItem(page + 1);
        });
    }

    private void render(int position) {
        for (int index = 0; index < binding.onboardingDots.getChildCount(); index++) {
            View dot = binding.onboardingDots.getChildAt(index);
            boolean current = index == position;
            dot.setSelected(current);
            dot.animate().scaleX(current ? 1.35f : 1f).scaleY(current ? 1.35f : 1f).setDuration(200).start();
        }
        boolean last = position == PAGES.length - 1;
        binding.onboardingNext.setText(last ? R.string.onboarding_start : R.string.onboarding_next);
        binding.onboardingSkip.setVisibility(last ? View.INVISIBLE : View.VISIBLE);
        if (pages[position] != null) enter(pages[position], PAGES[position]);
    }

    /** The phone rises into place, then the callout pops; with system animations off everything is simply shown. */
    private void enter(ItemOnboardingPageBinding view, Page page) {
        boolean motion = MainFragment.motionEnabled(this);
        float lift = getResources().getDimension(R.dimen.onboarding_lift);
        View[] moving = {view.onboardingPhone, view.onboardingStory};
        for (View target : moving) {
            target.animate().cancel();
            target.setAlpha(motion ? 0f : 1f);
            target.setTranslationY(motion ? lift : 0f);
            if (motion) target.animate().alpha(1f).translationY(0f).setDuration(600).setInterpolator(new DecelerateInterpolator(2f)).start();
        }
        view.onboardingStory.play();
        view.onboardingPhoneArt.play();
        View callout = view.onboardingCallout;
        callout.animate().cancel();
        if (page.calloutTitle() == NONE) return;
        callout.setAlpha(motion ? 0f : 1f);
        callout.setScaleX(motion ? 0.82f : 1f);
        callout.setScaleY(motion ? 0.82f : 1f);
        if (motion) callout.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(page.calloutDelay()).setDuration(420)
            .setInterpolator(new OvershootInterpolator(1.6f)).start();
    }

    private final class PageAdapter extends RecyclerView.Adapter<PageHolder> {
        @NonNull @Override public PageHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            return new PageHolder(ItemOnboardingPageBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
        }
        @Override public void onBindViewHolder(@NonNull PageHolder holder, int position) {
            Page page = PAGES[position];
            ItemOnboardingPageBinding view = holder.binding;
            view.onboardingTitle.setText(page.title());
            view.onboardingBody.setText(page.body());
            String[] labels = new String[page.labels().length];
            for (int index = 0; index < labels.length; index++) labels[index] = getString(page.labels()[index]);
            boolean story = page.screen() == NONE && page.phoneArt() == NONE;
            view.onboardingStory.setVisibility(story ? View.VISIBLE : View.GONE);
            view.onboardingPhone.setVisibility(story ? View.GONE : View.VISIBLE);
            if (story) view.onboardingStory.show(page.story(), labels);
            view.onboardingScreen.setVisibility(page.screen() == NONE ? View.GONE : View.VISIBLE);
            if (page.screen() != NONE) view.onboardingScreen.setImageResource(page.screen());
            view.onboardingPhoneArt.setVisibility(page.phoneArt() == NONE ? View.GONE : View.VISIBLE);
            if (page.phoneArt() != NONE) view.onboardingPhoneArt.show(page.phoneArt(), labels);
            bindCallout(view, page);
            pages[position] = view;
            if (position == binding.onboardingPages.getCurrentItem()) view.getRoot().post(() -> enter(view, page));
        }
        @Override public int getItemCount() { return PAGES.length; }
    }

    private void bindCallout(ItemOnboardingPageBinding view, Page page) {
        boolean shown = page.calloutTitle() != NONE;
        view.onboardingCallout.setVisibility(shown ? View.VISIBLE : View.GONE);
        if (!shown) return;
        view.onboardingCalloutIcon.setImageResource(page.calloutIcon());
        view.onboardingCalloutTitle.setText(page.calloutTitle());
        view.onboardingCalloutBody.setText(page.calloutBody());
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) view.onboardingCallout.getLayoutParams();
        params.gravity = Gravity.TOP | page.calloutGravity();
        params.topMargin = Math.round(page.calloutTopDp() * getResources().getDisplayMetrics().density);
        view.onboardingCallout.setLayoutParams(params);
    }

    private static final class PageHolder extends RecyclerView.ViewHolder {
        final ItemOnboardingPageBinding binding;
        PageHolder(ItemOnboardingPageBinding binding) { super(binding.getRoot()); this.binding = binding; }
    }

    @Override protected void onDestroy() {
        java.util.Arrays.fill(pages, null);
        super.onDestroy();
    }

}
