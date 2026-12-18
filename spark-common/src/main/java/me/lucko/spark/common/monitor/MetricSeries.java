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

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.LongConsumer;

final class MetricSeries<T> {
    private static final long RETENTION_MILLIS = TimeUnit.HOURS.toMillis(1);
    private static final int CAPACITY = (int) (RETENTION_MILLIS / Metrics.INTERVAL_MILLIS) + 1;
    private final Deque<Sample<T>> samples = new ArrayDeque<>();

    synchronized void record(long timestamp, T value) {
        prune(timestamp);
        if (this.samples.size() == CAPACITY) {
            this.samples.removeFirst();
        }
        this.samples.addLast(new Sample<>(timestamp, value));
    }

    private void prune(long now) {
        while (!this.samples.isEmpty() && this.samples.getFirst().timestamp < now - RETENTION_MILLIS) {
            this.samples.removeFirst();
        }
    }

    synchronized boolean writeTo(long now, LongConsumer start, IntConsumer delta, Consumer<T> value) {
        prune(now);
        if (this.samples.isEmpty()) {
            return false;
        }
        long previous = this.samples.getFirst().timestamp;
        start.accept(previous);
        for (Sample<T> sample : this.samples) {
            delta.accept((int) (sample.timestamp - previous));
            value.accept(sample.value);
            previous = sample.timestamp;
        }
        return true;
    }

    private static final class Sample<T> {
        final long timestamp;
        final T value;

        Sample(long timestamp, T value) {
            this.timestamp = timestamp;
            this.value = value;
        }
    }
}
