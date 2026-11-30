package com.stog.app.trip;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.Espresso.pressBack;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.assertion.ViewAssertions.doesNotExist;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static androidx.test.espresso.matcher.ViewMatchers.withText;

import androidx.annotation.StringRes;

import com.stog.app.R;

public final class TripDetailMore {
    private TripDetailMore() { }

    public static void choose(@StringRes int action) {
        onView(withId(R.id.action_more)).perform(click());
        onView(withText(action)).inRoot(isDialog()).perform(click());
    }

    public static void assertOffered(@StringRes int action) {
        onView(withId(R.id.action_more)).perform(click());
        onView(withText(action)).inRoot(isDialog()).check(matches(isDisplayed()));
        pressBack();
    }

    public static void assertNotOffered(@StringRes int action) {
        onView(withId(R.id.action_more)).perform(click());
        onView(withText(action)).inRoot(isDialog()).check(doesNotExist());
        pressBack();
    }
}
