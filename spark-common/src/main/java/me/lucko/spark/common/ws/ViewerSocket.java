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

/*
 * Modified on 8/9/2023 by fonnymunkey under GNU GPLv3 for 1.12.2 backport
 */

package me.lucko.spark.common.ws;

import me.lucko.spark.common.SparkPlatform;
import me.lucko.spark.common.sampler.Sampler;
import me.lucko.spark.common.sampler.window.ProfilingWindowUtils;
import me.lucko.spark.common.util.MediaTypes;
import me.lucko.spark.proto.SparkProtos;
import me.lucko.spark.proto.SparkSamplerProtos;
import me.lucko.spark.proto.SparkWebSocketProtos.PacketWrapper;
import me.lucko.spark.proto.SparkWebSocketProtos.ServerConnectResponse;
import me.lucko.spark.proto.SparkWebSocketProtos.ServerPong;
import me.lucko.spark.proto.SparkWebSocketProtos.ServerUpdateSamplerData;
import me.lucko.spark.proto.SparkWebSocketProtos.ServerUpdateStatistics;

import java.io.IOException;
import java.security.PublicKey;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

public final class ViewerSocket implements AutoCloseable {
    public static final int STATISTICS_INTERVAL_SECONDS = 10;

    private final SparkPlatform platform;
    private final Sampler.ExportProps exportProps;
    private final ViewerSocketConnection connection;
    private final Map<String, PublicKey> pendingKeys = new HashMap<>();
    private final long opened;
    private volatile long lastPing;
    private volatile String lastPayloadId;
    private volatile boolean closed;

    public ViewerSocket(SparkPlatform platform, Sampler.ExportProps exportProps) throws Exception {
        this.platform = platform;
        this.connection = new ViewerSocketConnection(platform, this::onPacket);
        this.connection.open();
        this.exportProps = exportProps.channelInfo(this.connection.getChannelInfo());
        this.opened = System.nanoTime();
    }

    public boolean isOpen() {
        return !this.closed && this.connection.isOpen();
    }

    public void checkTimeout() {
        long now = System.nanoTime();
        long ping = this.lastPing;
        if (ping == 0 ? now - this.opened > TimeUnit.MINUTES.toNanos(1) : now - ping > TimeUnit.SECONDS.toNanos(30)) {
            close();
        }
    }

    public String upload(Sampler sampler) throws IOException {
        SparkSamplerProtos.SamplerData data = sampler.toProto(this.platform, this.exportProps);
        return this.platform.getBytebinClient().postContent(data, MediaTypes.SPARK_SAMPLER_MEDIA_TYPE, "live").key();
    }

    public void processWindowRotate(Sampler sampler) {
        if (this.lastPing == 0 || !isOpen()) {
            return;
        }
        try {
            this.lastPayloadId = upload(sampler);
            this.connection.send(PacketWrapper.newBuilder().setServerUpdateSampler(
                    ServerUpdateSamplerData.newBuilder().setPayloadId(this.lastPayloadId)));
        } catch (Exception e) {
            this.platform.getPlugin().log(Level.WARNING, "Unable to update the live profile", e);
        }
    }

    public void sendUpdatedStatistics(SparkProtos.PlatformStatistics platform, SparkProtos.SystemStatistics system) {
        if (this.lastPing != 0 && isOpen()) {
            this.connection.send(PacketWrapper.newBuilder().setServerUpdateStatistics(
                    ServerUpdateStatistics.newBuilder().setPlatform(platform).setSystem(system)));
        }
    }

    private synchronized void onPacket(PacketWrapper packet, PublicKey key) {
        if (this.closed) {
            return;
        }
        switch (packet.getPacketCase()) {
            case CLIENT_PING:
                this.lastPing = System.nanoTime();
                this.connection.send(PacketWrapper.newBuilder().setServerPong(
                        ServerPong.newBuilder().setOk(true).setData(packet.getClientPing().getData())));
                break;
            case CLIENT_CONNECT:
                String id = packet.getClientConnect().getClientId();
                if (id.isEmpty() || id.length() > 64) {
                    return;
                }
                this.lastPing = System.nanoTime();
                if (this.platform.getTrustedKeyStore().isTrusted(key)) {
                    respond(id, ServerConnectResponse.State.ACCEPTED);
                } else if (this.pendingKeys.size() < 64 && key.equals(this.pendingKeys.computeIfAbsent(id, k -> key))) {
                    respond(id, ServerConnectResponse.State.UNTRUSTED);
                } else {
                    respond(id, ServerConnectResponse.State.REJECTED);
                }
                break;
            default:
                break;
        }
    }

    public synchronized boolean trust(String id) {
        PublicKey key = this.pendingKeys.remove(id);
        if (key == null || !isOpen()) {
            return false;
        }
        this.platform.getTrustedKeyStore().trust(key);
        respond(id, ServerConnectResponse.State.ACCEPTED);
        return true;
    }

    private void respond(String id, ServerConnectResponse.State state) {
        ServerConnectResponse.Builder response = ServerConnectResponse.newBuilder()
                .setClientId(id)
                .setState(state)
                .setSettings(ServerConnectResponse.Settings.newBuilder()
                        .setSamplerInterval(ProfilingWindowUtils.WINDOW_SIZE_SECONDS)
                        .setStatisticsInterval(STATISTICS_INTERVAL_SECONDS));
        if (this.lastPayloadId != null) {
            response.setLastPayloadId(this.lastPayloadId);
        }
        this.connection.send(PacketWrapper.newBuilder().setServerConnectResponse(response));
    }

    @Override
    public synchronized void close() {
        if (!this.closed) {
            this.closed = true;
            this.connection.send(PacketWrapper.newBuilder().setServerPong(ServerPong.newBuilder().setOk(false)));
            this.connection.close();
        }
    }
}