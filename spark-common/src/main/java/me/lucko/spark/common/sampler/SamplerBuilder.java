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

package me.lucko.spark.common.sampler;

import me.lucko.spark.common.SparkPlatform;
import me.lucko.spark.common.sampler.async.AsyncProfilerAccess;
import me.lucko.spark.common.sampler.async.AsyncSampler;
import me.lucko.spark.common.sampler.async.SampleCollector;
import me.lucko.spark.common.sampler.java.JavaSampler;
import me.lucko.spark.common.tick.TickHook;

import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Level;

/**
 * Builds {@link Sampler} instances.
 */
@SuppressWarnings("UnusedReturnValue")
public class SamplerBuilder {

    private SamplerMode mode = SamplerMode.EXECUTION;
    private double samplingInterval = -1;
    private boolean ignoreSleeping = false;
    private boolean ignoreNative = false;
    private boolean forceJavaSampler = false;
    private boolean allocLiveOnly = false;
    private long autoEndTime = -1;
    private boolean background = false;
    private ThreadDumper threadDumper = ThreadDumper.ALL;
    private Supplier<ThreadGrouper> threadGrouper = ThreadGrouper.BY_NAME;

    private int ticksOver = -1;
    private TickHook tickHook = null;

    public SamplerBuilder() {
    }

    public SamplerBuilder mode(SamplerMode mode) {
        this.mode = mode;
        return this;
    }

    public SamplerBuilder samplingInterval(double samplingInterval) {
        this.samplingInterval = samplingInterval;
        return this;
    }

    public SamplerBuilder completeAfter(long timeout, TimeUnit unit) {
        if (timeout <= 0) {
            throw new IllegalArgumentException("timeout > 0");
        }
        this.autoEndTime = System.currentTimeMillis() + unit.toMillis(timeout);
        return this;
    }

    public SamplerBuilder background(boolean background) {
        this.background = background;
        return this;
    }

    public SamplerBuilder threadDumper(ThreadDumper threadDumper) {
        this.threadDumper = threadDumper;
        return this;
    }

    public SamplerBuilder threadGrouper(Supplier<ThreadGrouper> threadGrouper) {
        this.threadGrouper = threadGrouper;
        return this;
    }

    public SamplerBuilder ticksOver(int ticksOver, TickHook tickHook) {
        this.ticksOver = ticksOver;
        this.tickHook = tickHook;
        return this;
    }

    public SamplerBuilder ignoreSleeping(boolean ignoreSleeping) {
        this.ignoreSleeping = ignoreSleeping;
        return this;
    }

    public SamplerBuilder ignoreNative(boolean ignoreNative) {
        this.ignoreNative = ignoreNative;
        return this;
    }

    public SamplerBuilder forceJavaSampler(boolean forceJavaSampler) {
        this.forceJavaSampler = forceJavaSampler;
        return this;
    }

    public SamplerBuilder allocLiveOnly(boolean allocLiveOnly) {
        this.allocLiveOnly = allocLiveOnly;
        return this;
    }

    public Sampler start(SparkPlatform platform) throws UnsupportedOperationException {
        Sampler sampler = build(platform);
        sampler.start();
        return sampler;
    }

    public Sampler build(SparkPlatform platform) {
        if (this.samplingInterval <= 0) {
            throw new IllegalArgumentException("samplingInterval = " + this.samplingInterval);
        }

        if (this.mode != SamplerMode.EXECUTION && this.forceJavaSampler) {
            String modeName = this.mode == SamplerMode.LOCK ? "Lock" : "Allocation";
            throw new UnsupportedOperationException(modeName + " profiling requires async-profiler. Remove --force-java-sampler.");
        }

        AsyncProfilerAccess asyncProfiler = AsyncProfilerAccess.getInstance(platform);

        boolean onlyTicksOverMode = this.ticksOver != -1 && this.tickHook != null;
        boolean canUseAsyncProfiler = !this.forceJavaSampler && asyncProfiler.checkSupported(platform) && (!onlyTicksOverMode || platform.getTickReporter() != null);
        boolean ignoreSleeping = this.ignoreSleeping;

        if (this.mode == SamplerMode.ALLOCATION) {
            if (!canUseAsyncProfiler || asyncProfiler.getAllocationProfilingEvent() == null) {
                throw new UnsupportedOperationException("Allocation profiling requires async-profiler's alloc event.");
            }
            if (ignoreSleeping) {
                platform.getPlugin().log(Level.WARNING, "Ignoring sleeping threads is not supported in allocation profiling mode. Sleeping threads will be included in the results.");
                ignoreSleeping = false;
            }
        } else if (this.mode == SamplerMode.LOCK) {
            if (onlyTicksOverMode) {
                throw new UnsupportedOperationException("Lock waits can span ticks. Remove --only-ticks-over to use --lock.");
            }
            if (!canUseAsyncProfiler || asyncProfiler.getLockProfilingEvent() == null) {
                throw new UnsupportedOperationException("Lock profiling requires async-profiler's lock event, which is unavailable on this JVM or platform.");
            }
            if (ignoreSleeping) {
                platform.getPlugin().log(Level.WARNING, "Ignoring --ignore-sleeping because parked threads can be waiting for locks.");
                ignoreSleeping = false;
            }
        }

        int interval = (int) (this.mode == SamplerMode.ALLOCATION ? this.samplingInterval : this.samplingInterval * 1000d);
        if (this.mode == SamplerMode.LOCK && interval == 0) {
            throw new IllegalArgumentException("The lock profiling interval must be at least 0.001 ms.");
        }

        SamplerSettings settings = new SamplerSettings(interval, this.threadDumper, this.threadGrouper.get(), this.autoEndTime, this.background, ignoreSleeping, this.ignoreNative);

        Sampler sampler;
        if (canUseAsyncProfiler) {
            SampleCollector<?> collector;
            switch (this.mode) {
                case ALLOCATION:
                    collector = new SampleCollector.Allocation(interval, this.allocLiveOnly);
                    break;
                case LOCK:
                    collector = new SampleCollector.Lock(interval);
                    break;
                default:
                    collector = new SampleCollector.Execution(interval);
            }
            sampler = onlyTicksOverMode
                    ? new AsyncSampler(platform, settings, collector, this.ticksOver)
                    : new AsyncSampler(platform, settings, collector);
        } else {
            sampler = onlyTicksOverMode
                    ? new JavaSampler(platform, settings, this.tickHook, this.ticksOver)
                    : new JavaSampler(platform, settings);
        }

        return sampler;
    }

}
