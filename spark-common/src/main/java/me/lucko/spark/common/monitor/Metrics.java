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

package me.lucko.spark.common.monitor;

import me.lucko.spark.common.SparkPlatform;
import me.lucko.spark.common.monitor.cpu.CpuMonitor;
import me.lucko.spark.common.monitor.memory.MemoryAllocationInfo;
import me.lucko.spark.common.monitor.ping.PingStatistics;
import me.lucko.spark.common.monitor.ping.PingSummary;
import me.lucko.spark.common.monitor.tick.SparkTickStatistics;
import me.lucko.spark.common.monitor.tick.TickStatistics;
import me.lucko.spark.common.platform.PlatformStatisticsProvider;
import me.lucko.spark.common.platform.world.AsyncWorldInfoProvider;
import me.lucko.spark.common.platform.world.WorldInfoProvider;
import me.lucko.spark.proto.SparkProtos;
import me.lucko.spark.proto.SparkProtos.AveragesMetricSeries;
import me.lucko.spark.proto.SparkProtos.DoubleMetricSeries;
import me.lucko.spark.proto.SparkProtos.MemoryUsage;
import me.lucko.spark.proto.SparkProtos.MemoryUsageMetricSeries;
import me.lucko.spark.proto.SparkProtos.RollingAverageValues;
import me.lucko.spark.proto.SparkProtos.WorldInfoMetricSeries;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;

public final class Metrics implements AutoCloseable {
    public static final int INTERVAL_MILLIS = 10_000;

    private final SparkPlatform platform;
    private final AsyncWorldInfoProvider worlds;
    private final MemoryAllocationInfo allocationInfo = new MemoryAllocationInfo();
    private final long startMillis = System.currentTimeMillis();
    private final long startNanos = System.nanoTime();
    private final MetricSeries<Double> tps = new MetricSeries<>();
    private final MetricSeries<RollingAverageValues> tickDuration = new MetricSeries<>();
    private final MetricSeries<Double> cpuProcess = new MetricSeries<>();
    private final MetricSeries<Double> cpuSystem = new MetricSeries<>();
    private final MetricSeries<MemoryUsage> heap = new MetricSeries<>();
    private final MetricSeries<MemoryUsage> nonHeap = new MetricSeries<>();
    private final MetricSeries<Double> allocation = new MetricSeries<>();
    private volatile MetricSeries<WorldInfoMetricSeries.Values> worldInfo = new MetricSeries<>();
    private final MetricSeries<RollingAverageValues> playerPing = new MetricSeries<>();
    private long lastTpsSamples;
    private long lastDurationSamples;
    private ScheduledFuture<?> task;
    private CompletableFuture<WorldInfoProvider.CountsResult> pendingWorld;

    public Metrics(SparkPlatform platform) {
        this.platform = platform;
        this.worlds = new AsyncWorldInfoProvider(platform, platform.getPlugin().createWorldInfoProvider());
    }

    public MemoryAllocationInfo getAllocationInfo() {
        return this.allocationInfo;
    }

    public void start() {
        this.allocationInfo.poll();
        this.task = MonitoringExecutor.INSTANCE.scheduleWithFixedDelay(this::collect, INTERVAL_MILLIS, INTERVAL_MILLIS, TimeUnit.MILLISECONDS);
    }

    @Override
    public synchronized void close() {
        if (this.task != null) {
            this.task.cancel(false);
            this.task = null;
        }
        cancelWorldPoll();
    }

    public synchronized void resetWorld(boolean connected) {
        this.worldInfo = connected ? new MetricSeries<>() : null;
        cancelWorldPoll();
    }

    private void cancelWorldPoll() {
        if (this.pendingWorld != null) {
            this.pendingWorld.cancel(false);
            this.pendingWorld = null;
        }
    }

    private long now() {
        return this.startMillis + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - this.startNanos);
    }

    private void collect() {
        long now = now();
        try {
            double process = CpuMonitor.lastProcessLoad();
            double system = CpuMonitor.lastSystemLoad();
            if (process >= 0) this.cpuProcess.record(now, process);
            if (system >= 0) this.cpuSystem.record(now, system);

            MemoryMXBean memory = ManagementFactory.getMemoryMXBean();
            this.heap.record(now, PlatformStatisticsProvider.memoryUsageProto(memory.getHeapMemoryUsage()));
            this.nonHeap.record(now, PlatformStatisticsProvider.memoryUsageProto(memory.getNonHeapMemoryUsage()));
            double rate = this.allocationInfo.poll();
            if (rate >= 0) this.allocation.record(now, rate);

            collectTicks(now);
            collectWorld();
            PingStatistics ping = this.platform.getPingStatistics();
            PingSummary summary = ping == null ? null : ping.poll();
            if (summary != null) {
                this.playerPing.record(now, RollingAverageValues.newBuilder()
                        .setMean(summary.mean()).setMax(summary.max()).setMin(summary.min())
                        .setMedian(summary.median()).setPercentile95(summary.percentile95th()).build());
            }
        } catch (RuntimeException e) {
            this.platform.getPlugin().log(Level.WARNING, "Failed to collect performance metrics", e);
        }
    }

    private void collectTicks(long now) {
        TickStatistics stats = this.platform.getTickStatistics();
        if (stats == null) {
            return;
        }
        boolean hasTps = true;
        boolean hasDuration = stats.isDurationSupported();
        if (stats instanceof SparkTickStatistics) {
            SparkTickStatistics ticks = (SparkTickStatistics) stats;
            long tpsSamples = ticks.tpsSamples();
            long durationSamples = ticks.durationSamples();
            hasTps = tpsSamples != this.lastTpsSamples;
            hasDuration = durationSamples != this.lastDurationSamples;
            this.lastTpsSamples = tpsSamples;
            this.lastDurationSamples = durationSamples;
        }
        if (hasTps) {
            this.tps.record(now, stats.tps10Sec());
        }
        if (hasDuration) {
            this.tickDuration.record(now, PlatformStatisticsProvider.rollingAvgProto(stats.duration10Sec()));
        }
    }

    private synchronized void collectWorld() {
        MetricSeries<WorldInfoMetricSeries.Values> worldInfo = this.worldInfo;
        if (this.task == null || worldInfo == null || (this.pendingWorld != null && !this.pendingWorld.isDone())) {
            return;
        }
        this.pendingWorld = this.worlds.pollCounts();
        if (this.pendingWorld == null) {
            return;
        }
        this.pendingWorld.whenCompleteAsync((counts, error) -> {
            if (counts != null) {
                worldInfo.record(now(), WorldInfoMetricSeries.Values.newBuilder()
                        .setPlayers(counts.players()).setEntities(counts.entities())
                        .setTileEntities(counts.tileEntities()).setChunks(counts.chunks()).build());
            } else if (error != null && !(error instanceof CancellationException)) {
                this.platform.getPlugin().log(Level.WARNING, "Failed to collect world counts", error);
            }
        }, MonitoringExecutor.INSTANCE);
    }

    public SparkProtos.Metrics exportProto() {
        long now = now();
        SparkProtos.Metrics.Builder metrics = SparkProtos.Metrics.newBuilder();
        writeDoubles(now, this.tps, metrics::setTps);
        writeAverages(now, this.tickDuration, metrics::setTickDuration);
        writeDoubles(now, this.cpuProcess, metrics::setCpuUsageProcess);
        writeDoubles(now, this.cpuSystem, metrics::setCpuUsageSystem);
        writeMemory(now, this.heap, metrics::setMemoryUsageHeap);
        writeMemory(now, this.nonHeap, metrics::setMemoryUsageNonHeap);
        writeDoubles(now, this.allocation, metrics::setMemoryAllocation);
        writeAverages(now, this.playerPing, metrics::setPlayerPing);
        MetricSeries<WorldInfoMetricSeries.Values> worldInfo = this.worldInfo;
        if (worldInfo != null) {
            WorldInfoMetricSeries.Builder world = WorldInfoMetricSeries.newBuilder();
            if (worldInfo.writeTo(now, world::setStartTimestampMs, world::addTimestampDeltasMs, world::addValues)) {
                metrics.setWorldInfo(world);
            }
        }
        return metrics.build();
    }

    private static void writeDoubles(long now, MetricSeries<Double> series, Consumer<DoubleMetricSeries.Builder> setter) {
        DoubleMetricSeries.Builder builder = DoubleMetricSeries.newBuilder();
        if (series.writeTo(now, builder::setStartTimestampMs, builder::addTimestampDeltasMs, builder::addValues)) {
            setter.accept(builder);
        }
    }

    private static void writeAverages(long now, MetricSeries<RollingAverageValues> series, Consumer<AveragesMetricSeries.Builder> setter) {
        AveragesMetricSeries.Builder builder = AveragesMetricSeries.newBuilder();
        if (series.writeTo(now, builder::setStartTimestampMs, builder::addTimestampDeltasMs, builder::addValues)) {
            setter.accept(builder);
        }
    }

    private static void writeMemory(long now, MetricSeries<MemoryUsage> series, Consumer<MemoryUsageMetricSeries.Builder> setter) {
        MemoryUsageMetricSeries.Builder builder = MemoryUsageMetricSeries.newBuilder();
        if (series.writeTo(now, builder::setStartTimestampMs, builder::addTimestampDeltasMs, builder::addValues)) {
            setter.accept(builder);
        }
    }
}
