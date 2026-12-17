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

import com.google.protobuf.ByteString;
import me.lucko.spark.common.SparkPlatform;
import me.lucko.spark.common.util.SparkThreadFactory;
import me.lucko.spark.proto.SparkSamplerProtos.SocketChannelInfo;
import me.lucko.spark.proto.SparkWebSocketProtos.PacketWrapper;
import me.lucko.spark.proto.SparkWebSocketProtos.RawPacket;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.drafts.Draft_6455;
import org.java_websocket.handshake.ServerHandshake;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.PublicKey;
import java.security.Signature;
import java.util.Base64;
import java.util.Collections;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;
import java.util.logging.Level;

final class ViewerSocketConnection extends WebSocketClient implements AutoCloseable {
    private static final SparkThreadFactory CONNECTION_THREADS = new SparkThreadFactory();
    private static final int TIMEOUT_MILLIS = 10000;
    private static final String USER_AGENT = "spark-plugin";
    private static final int VERSION = 1;
    private static final CryptoAlgorithm CRYPTO = CryptoAlgorithm.RSA2048;

    private final SparkPlatform platform;
    private final BiConsumer<PacketWrapper, PublicKey> listener;
    private final KeyPair keys = CRYPTO.generateKeyPair();
    private final String channelId;
    private final CountDownLatch handshake = new CountDownLatch(1);

    ViewerSocketConnection(SparkPlatform platform, BiConsumer<PacketWrapper, PublicKey> listener) throws Exception {
        this(platform, listener, createChannel(platform.getBytesocksHost()));
    }

    private ViewerSocketConnection(SparkPlatform platform, BiConsumer<PacketWrapper, PublicKey> listener, String channelId) {
        super(URI.create("wss://" + platform.getBytesocksHost() + "/" + channelId), new Draft_6455(),
                Collections.singletonMap("User-Agent", USER_AGENT), TIMEOUT_MILLIS);
        this.platform = platform;
        this.listener = listener;
        this.channelId = channelId;
        setDaemon(true);
    }

    private static String createChannel(String host) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) URI.create("https://" + host + "/create").toURL().openConnection();
        connection.setConnectTimeout(TIMEOUT_MILLIS);
        connection.setReadTimeout(TIMEOUT_MILLIS);
        connection.setRequestProperty("User-Agent", USER_AGENT);
        FutureTask<String> request = new FutureTask<>(() -> {
            try {
                int status = connection.getResponseCode();
                if (status != HttpURLConnection.HTTP_CREATED) {
                    throw new IOException("Unable to create live viewer channel: HTTP " + status);
                }
                String id = connection.getHeaderField("Location");
                if (id == null || id.isEmpty()) {
                    throw new IOException("Live viewer relay returned no channel id");
                }
                return id;
            } finally {
                connection.disconnect();
            }
        });
        CONNECTION_THREADS.newThread(request).start();
        try {
            return request.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException | TimeoutException e) {
            if (request.cancel(true)) {
                CONNECTION_THREADS.newThread(connection::disconnect).start();
            }
            throw e;
        }
    }

    void open() throws IOException, InterruptedException {
        CompletableFuture<Socket> transport = new CompletableFuture<>();
        setDnsResolver(uri -> {
            transport.complete(getSocket());
            return InetAddress.getByName(uri.getHost());
        });
        connect();
        try {
            if (!this.handshake.await(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) {
                throw new SocketTimeoutException("Live viewer handshake timed out");
            }
            if (!isOpen()) {
                throw new IOException("Unable to connect to the live viewer relay");
            }
        } catch (IOException | InterruptedException e) {
            transport.thenAccept(socket -> {
                try {
                    socket.close();
                } catch (IOException ex) {
                    this.platform.getPlugin().log(Level.FINE, "Unable to close live viewer socket", ex);
                }
            });
            throw e;
        }
    }

    SocketChannelInfo getChannelInfo() {
        return SocketChannelInfo.newBuilder()
                .setChannelId(this.channelId)
                .setPublicKey(ByteString.copyFrom(this.keys.getPublic().getEncoded()))
                .build();
    }

    @Override
    public void onOpen(ServerHandshake handshake) {
        this.handshake.countDown();
    }

    @Override
    public void onClose(int code, String reason, boolean remote) {
        this.handshake.countDown();
    }

    @Override
    public void onMessage(String data) {
        try {
            RawPacket packet = RawPacket.parseFrom(Base64.getDecoder().decode(data));
            if (packet.getVersion() != VERSION || packet.getPublicKey().isEmpty()) {
                return;
            }

            PublicKey key = CRYPTO.decodePublicKey(packet.getPublicKey());
            Signature verifier = CRYPTO.createSignature();
            verifier.initVerify(key);
            verifier.update(packet.getMessage().asReadOnlyByteBuffer());
            if (verifier.verify(packet.getSignature().toByteArray())) {
                this.listener.accept(PacketWrapper.parseFrom(packet.getMessage()), key);
            }
        } catch (GeneralSecurityException | IOException | IllegalArgumentException e) {
            this.platform.getPlugin().log(Level.FINE, "Invalid live viewer packet", e);
        }
    }

    @Override
    public void onError(Exception error) {
        this.handshake.countDown();
        this.platform.getPlugin().log(Level.WARNING, "Live viewer connection failed", error);
    }

    void send(PacketWrapper.Builder packet) {
        if (!isOpen()) {
            return;
        }
        try {
            ByteString message = packet.build().toByteString();
            Signature signer = CRYPTO.createSignature();
            signer.initSign(this.keys.getPrivate());
            signer.update(message.asReadOnlyByteBuffer());
            RawPacket raw = RawPacket.newBuilder()
                    .setVersion(VERSION)
                    .setMessage(message)
                    .setSignature(ByteString.copyFrom(signer.sign()))
                    .build();
            send(Base64.getEncoder().encodeToString(raw.toByteArray()));
        } catch (GeneralSecurityException | RuntimeException e) {
            this.platform.getPlugin().log(Level.WARNING, "Unable to send live viewer packet", e);
        }
    }

    @Override
    public void close() {
        close(1001, "spark plugin disconnected");
    }
}