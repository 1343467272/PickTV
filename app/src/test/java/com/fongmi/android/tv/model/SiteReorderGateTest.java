package com.fongmi.android.tv.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SiteReorderGateTest {

    private static final class FakeClock implements SiteReorderGate.Clock {
        long now;

        @Override
        public long now() {
            return now;
        }

        void advance(long ms) {
            now += ms;
        }
    }

    @Test
    public void waitsForQuietBeforeFirstReorder() {
        FakeClock clock = new FakeClock();
        SiteReorderGate gate = new SiteReorderGate(clock, 700, 2500, 1);
        gate.onListChanged();
        assertFalse(gate.canReorder());
        clock.advance(699);
        assertFalse(gate.canReorder());
        clock.advance(1);
        assertTrue(gate.canReorder());
    }

    @Test
    public void newArrivalRestartsQuietWindow() {
        FakeClock clock = new FakeClock();
        SiteReorderGate gate = new SiteReorderGate(clock, 700, 2500, 1);
        gate.onListChanged();
        clock.advance(600);
        gate.onListChanged();
        clock.advance(300);
        assertFalse(gate.canReorder());
        clock.advance(400);
        assertTrue(gate.canReorder());
    }

    @Test
    public void respectsReorderBudget() {
        FakeClock clock = new FakeClock();
        SiteReorderGate gate = new SiteReorderGate(clock, 0, 2500, 1);
        gate.onListChanged();
        assertTrue(gate.canReorder());
        gate.onReordered();
        assertEquals(1, gate.reorders());
        clock.advance(10000);
        assertFalse(gate.canReorder());
    }

    @Test
    public void enforcesMinimumIntervalBetweenReorders() {
        FakeClock clock = new FakeClock();
        SiteReorderGate gate = new SiteReorderGate(clock, 0, 2500, 2);
        gate.onListChanged();
        assertTrue(gate.canReorder());
        gate.onReordered();
        clock.advance(1000);
        assertFalse(gate.canReorder());
        clock.advance(1500);
        assertTrue(gate.canReorder());
        gate.onReordered();
        clock.advance(10000);
        assertFalse(gate.canReorder());
    }

    @Test
    public void userTouchFreezesOrderForGood() {
        FakeClock clock = new FakeClock();
        SiteReorderGate gate = new SiteReorderGate(clock, 0, 0, 5);
        gate.onListChanged();
        gate.freeze();
        clock.advance(10000);
        assertFalse(gate.canReorder());
        assertTrue(gate.isFrozen());
    }

    @Test
    public void resetStartsAFreshSearch() {
        FakeClock clock = new FakeClock();
        SiteReorderGate gate = new SiteReorderGate(clock, 0, 0, 1);
        gate.onListChanged();
        gate.freeze();
        gate.reset();
        assertFalse(gate.isFrozen());
        assertEquals(0, gate.reorders());
        assertFalse(gate.canReorder());
        gate.onListChanged();
        assertTrue(gate.canReorder());
    }
}
