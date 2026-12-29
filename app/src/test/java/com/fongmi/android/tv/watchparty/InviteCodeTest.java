package com.fongmi.android.tv.watchparty;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class InviteCodeTest {

    @Test
    public void parsesPercentEncodedInvite() {
        InviteCode.Invite invite = InviteCode.parse("picktv://party?server=https%3A%2F%2Fparty.example.com&room=a10b0c");
        assertNotNull(invite);
        assertEquals("https://party.example.com", invite.server);
        assertEquals("A10B0C", invite.room);
    }

    @Test
    public void parsesRawInviteAndTrimsTrailingSlash() {
        InviteCode.Invite invite = InviteCode.parse("  picktv://party?server=https://party.example.com/&room=A10B0C  ");
        assertNotNull(invite);
        assertEquals("https://party.example.com", invite.server);
        assertEquals("A10B0C", invite.room);
    }

    @Test
    public void toleratesExtraPathSegment() {
        InviteCode.Invite invite = InviteCode.parse("picktv://party/invite?server=https://party.example.com&room=A10B0C");
        assertNotNull(invite);
        assertEquals("A10B0C", invite.room);
    }

    @Test
    public void rejectsForeignOrIncompleteText() {
        assertNull(InviteCode.parse(null));
        assertNull(InviteCode.parse(""));
        assertNull(InviteCode.parse("   "));
        assertNull(InviteCode.parse("https://party.example.com"));
        assertNull(InviteCode.parse("picktv://other?server=https://party.example.com&room=A10B0C"));
        assertNull(InviteCode.parse("picktv://party?room=A10B0C"));
        assertNull(InviteCode.parse("picktv://party?server=https://party.example.com"));
        assertNull(InviteCode.parse("picktv://party?server=%20&room=A10B0C"));
        assertNull(InviteCode.parse("picktv://party?server=https://party.example.com&room=ABI010"));
        assertNull(InviteCode.parse("picktv://party?server=https://party.example.com&room=ABC10"));
    }

    @Test
    public void roundTripsRoomCodeNormalization() {
        InviteCode.Invite invite = InviteCode.parse("picktv://party?server=https://party.example.com&room=abc10c");
        assertNotNull(invite);
        assertEquals("ABC10C", invite.room);
    }
}
