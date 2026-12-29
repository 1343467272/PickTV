package com.github.tvbox.osc.util;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Pure JVM tests for the low-end device heuristic. The target box (1GB RAM,
 * quad-core Cortex-A7) must be detected as low-end, while a reasonably
 * provisioned 8-core device with plenty of RAM must not be.
 */
public class DeviceProfileTest {

    private static final long MB = 1024L * 1024L;

    @Test
    public void oneGbQuadCoreIsLowEnd() {
        assertTrue(DeviceProfile.compute(1024L * MB, 96, 4));
    }

    @Test
    public void oneGbEightCoreIsStillLowEndBecauseOfRam() {
        assertTrue(DeviceProfile.compute(1024L * MB, 96, 8));
    }

    @Test
    public void twoGbQuadCoreIsLowEndBecauseOfCpu() {
        assertTrue(DeviceProfile.compute(2048L * MB, 192, 4));
    }

    @Test
    public void threeGbEightCoreHighMemoryClassIsNotLowEnd() {
        assertFalse(DeviceProfile.compute(3072L * MB, 256, 8));
    }

    @Test
    public void onePointFiveGbBoundaryIsLowEnd() {
        assertTrue(DeviceProfile.compute(1536L * MB, 256, 8));
    }

    @Test
    public void justAboveOnePointFiveGbIsNotLowEnd() {
        assertFalse(DeviceProfile.compute(1536L * MB + 1L, 256, 8));
    }

    @Test
    public void memoryClassBoundaryAt128IsLowEnd() {
        assertTrue(DeviceProfile.compute(2048L * MB, 128, 8));
    }

    @Test
    public void memoryClassAbove128IsNotLowEnd() {
        assertFalse(DeviceProfile.compute(2048L * MB, 129, 8));
    }

    @Test
    public void unknownMemoryWithManyCoresIsNotLowEnd() {
        assertFalse(DeviceProfile.compute(0L, 0, 8));
    }

    @Test
    public void unknownCoreCountDoesNotTriggerCpuRule() {
        assertFalse(DeviceProfile.compute(3072L * MB, 256, 0));
    }
}
