package com.fongmi.android.tv.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Ordering rules for Windows transcode sessions: at most one stays alive. */
public class WindowsFetchSessionsTest {

    private final List<String> closed = new ArrayList<>();
    private final WindowsFetchSessions sessions = new WindowsFetchSessions(closed::add);

    @Test
    public void secondSessionRetiresTheFirst() {
        long first = sessions.nextAttempt();
        assertTrue(sessions.establish("s1", first));

        long second = sessions.nextAttempt();
        assertTrue(sessions.establish("s2", second));

        assertEquals(List.of("s1"), closed);
        assertEquals(List.of("s2"), sessions.live());
    }

    @Test
    public void closeAllClosesTheRemainingSession() {
        assertTrue(sessions.establish("s1", sessions.nextAttempt()));

        sessions.closeAll();

        assertEquals(List.of("s1"), closed);
        assertTrue(sessions.live().isEmpty());
    }

    @Test
    public void closeAllDoesNotCloseTheSameSessionTwice() {
        assertTrue(sessions.establish("s1", sessions.nextAttempt()));

        sessions.closeAll();
        sessions.closeAll();

        assertEquals(List.of("s1"), closed);
    }

    @Test
    public void staleReplyClosesItselfInsteadOfTheNewerSession() {
        // Two requests overlap: the first is still in flight when the second one starts.
        long slow = sessions.nextAttempt();
        long fast = sessions.nextAttempt();
        assertTrue(sessions.establish("fast", fast));

        assertFalse(sessions.establish("slow", slow));

        assertEquals(List.of("slow"), closed);
        assertEquals(List.of("fast"), sessions.live());
    }

    @Test
    public void restartKeepsOnlyTheNewestSession() {
        long one = sessions.nextAttempt();
        assertTrue(sessions.establish("s1", one));
        long two = sessions.nextAttempt();
        assertTrue(sessions.establish("s2", two));
        long three = sessions.nextAttempt();
        assertTrue(sessions.establish("s3", three));

        assertEquals(Arrays.asList("s1", "s2"), closed);
        assertEquals(List.of("s3"), sessions.live());
    }

    @Test
    public void repeatedOpenOfTheSamePlayerDoesNotAccumulate() {
        for (int i = 0; i < 5; i++) {
            assertTrue(sessions.establish("s" + i, sessions.nextAttempt()));
        }

        assertEquals(List.of("s0", "s1", "s2", "s3"), closed);
        assertEquals(List.of("s4"), sessions.live());
    }
}
