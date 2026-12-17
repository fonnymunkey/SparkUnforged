/*
 * This file is part of spark.
 *
 *  Copyright (c) lucko (Luck) <luck@lucko.me>
 *  Copyright (c) contributors
 *
 *  This program is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  This program is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package me.lucko.spark.common.monitor.memory;

import com.sun.management.ThreadMXBean;
import me.lucko.spark.common.monitor.Metrics;
import me.lucko.spark.common.util.JavaVersion;
import me.lucko.spark.common.util.RollingAverage;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

public final class MemoryAllocationInfo {
    private static final int SAMPLES_PER_MINUTE = (int) (TimeUnit.MINUTES.toMillis(1) / Metrics.INTERVAL_MILLIS);

    private final RollingAverage average1Min = new RollingAverage(SAMPLES_PER_MINUTE);
    private final RollingAverage average5Min = new RollingAverage(5 * SAMPLES_PER_MINUTE);
    private final RollingAverage average15Min = new RollingAverage(15 * SAMPLES_PER_MINUTE);

    private final ThreadMXBean bean = allocationBean();
    private Method totalMethod = this.bean == null ? null : findTotalMethod();
    private long previousTimeNanos;
    private long previousTotal = -1;
    private long[] previousIds;
    private long[] previousBytes;

    private static ThreadMXBean allocationBean() {
        try {
            java.lang.management.ThreadMXBean bean = ManagementFactory.getThreadMXBean();
            if (!(bean instanceof ThreadMXBean)) {
                return null;
            }
            ThreadMXBean extended = (ThreadMXBean) bean;
            if (!extended.isThreadAllocatedMemorySupported()) {
                return null;
            }
            return extended;
        } catch (NoClassDefFoundError | SecurityException | UnsupportedOperationException e) {
            return null;
        }
    }

    private static Method findTotalMethod() {
        if (JavaVersion.getJavaVersion() < 21) {
            return null;
        }
        try {
            return ThreadMXBean.class.getMethod("getTotalThreadAllocatedBytes");
        } catch (NoSuchMethodException | SecurityException e) {
            return null;
        }
    }

    public synchronized double poll() {
        if (this.bean == null) {
            return -1;
        }

        long allocated;
        try {
            if (!this.bean.isThreadAllocatedMemoryEnabled()) {
                reset();
                return -1;
            }
            allocated = allocatedSinceLastPoll();
        } catch (SecurityException | UnsupportedOperationException e) {
            reset();
            return -1;
        }

        long now = System.nanoTime();
        long elapsedNanos = now - this.previousTimeNanos;
        this.previousTimeNanos = now;
        if (allocated < 0 || elapsedNanos <= 0) {
            clearAverages();
            return -1;
        }

        double rate = allocated * 1_000_000_000.0 / elapsedNanos;
        BigDecimal sample = BigDecimal.valueOf(rate);
        this.average1Min.add(sample);
        this.average5Min.add(sample);
        this.average15Min.add(sample);
        return rate;
    }

    private void reset() {
        this.previousTotal = -1;
        this.previousIds = null;
        this.previousBytes = null;
        this.previousTimeNanos = 0;
        clearAverages();
    }

    private void clearAverages() {
        this.average1Min.clear();
        this.average5Min.clear();
        this.average15Min.clear();
    }

    private long allocatedSinceLastPoll() {
        if (this.totalMethod != null) {
            try {
                long total = (long) this.totalMethod.invoke(this.bean);
                if (total >= 0) {
                    long previous = this.previousTotal;
                    this.previousTotal = total;
                    return previous < 0 || total < previous ? -1 : total - previous;
                }
                this.totalMethod = null;
            } catch (ReflectiveOperationException e) {
                this.totalMethod = null;
            }
        }

        long[] ids = this.bean.getAllThreadIds();
        Arrays.sort(ids);
        long[] bytes = this.bean.getThreadAllocatedBytes(ids);
        long allocated = 0;
        boolean sampled = false;
        if (this.previousIds != null) {
            int previous = 0;
            for (int i = 0; i < ids.length; i++) {
                while (previous < this.previousIds.length && this.previousIds[previous] < ids[i]) {
                    previous++;
                }
                long before = previous < this.previousIds.length && this.previousIds[previous] == ids[i]
                        ? this.previousBytes[previous] : 0;
                if (before >= 0 && bytes[i] >= before) {
                    allocated += bytes[i] - before;
                    sampled = true;
                }
            }
        }
        this.previousIds = ids;
        this.previousBytes = bytes;
        return sampled ? allocated : -1;
    }

    public RollingAverage bytesPerSecond1Min() {
        return this.average1Min;
    }

    public RollingAverage bytesPerSecond5Min() {
        return this.average5Min;
    }

    public RollingAverage bytesPerSecond15Min() {
        return this.average15Min;
    }
}
