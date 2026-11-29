package com.stog.app.trip;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public final class InvitationInputTest {
    private static final String TOKEN = "n4mYxW5u4nS5JH1xQjQfn0zhvCq8kG9GqfdrkZ5ve08";

    @Test public void acceptsCanonicalRawTokenAndOnlyTheExactCustomUri() {
        assertEquals(TOKEN, InvitationInput.parse(TOKEN));
        assertEquals(TOKEN, InvitationInput.parse("stog://trip-invitations/" + TOKEN));
        assertNull(InvitationInput.parse("stog://trip-invitations/" + TOKEN + "?forged=1"));
        assertNull(InvitationInput.parse("https://trip-invitations/" + TOKEN));
        assertNull(InvitationInput.parse(TOKEN + "="));
        assertEquals(TOKEN, InvitationInput.parse("https://invite.example/join#" + TOKEN, "invite.example"));
        assertEquals(TOKEN, InvitationInput.parse("초대합니다 https://invite.example/join#" + TOKEN + " 10분", "invite.example"));
        assertNull(InvitationInput.parse("https://other.example/join#" + TOKEN, "invite.example"));
        assertNull(InvitationInput.parse("https://invite.example/join?x=1#" + TOKEN, "invite.example"));
        assertNull(InvitationInput.parse("https://invite.example/other#" + TOKEN, "invite.example"));
        assertEquals(TOKEN, InvitationInput.parse("서울 여행에 초대합니다.\nstog://trip-invitations/" + TOKEN + "\n10분 안에 참여해 주세요."));
        assertNull(InvitationInput.parse("초대합니다 stog://trip-invitations/" + TOKEN + "?forged=1 확인"));
    }
}
