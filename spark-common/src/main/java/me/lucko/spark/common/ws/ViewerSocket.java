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
import me.lucko.spark.common.util.MediaTypes;
import me.lucko.spark.proto.SparkSamplerProtos;
import me.lucko.spark.proto.SparkWebSocketProtos.PacketWrapper;
import me.lucko.spark.proto.SparkWebSocketProtos.ServerUpdateSamplerData;

import java.io.IOException;
import java.util.logging.Level;

public final class ViewerSocket extends ViewerSession {
    private final Sampler.ExportProps exportProps;

    public ViewerSocket(SparkPlatform platform, Sampler.ExportProps exportProps) throws Exception {
        super(platform);
        this.exportProps = exportProps.channelInfo(getChannelInfo());
    }

    public String upload(Sampler sampler) throws IOException {
        SparkSamplerProtos.SamplerData data = sampler.toProto(this.platform, this.exportProps);
        return this.platform.getBytebinClient().postContent(data, MediaTypes.SPARK_SAMPLER_MEDIA_TYPE, "live").key();
    }

    public void processWindowRotate(Sampler sampler) {
        if (!hasViewer()) {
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
}