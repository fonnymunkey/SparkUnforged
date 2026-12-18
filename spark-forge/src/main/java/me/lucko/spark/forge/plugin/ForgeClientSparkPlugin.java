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

package me.lucko.spark.forge.plugin;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import me.lucko.spark.common.command.modules.HealthModule;
import me.lucko.spark.common.platform.MetadataProvider;
import me.lucko.spark.common.platform.PlatformInfo;
import me.lucko.spark.common.platform.world.WorldInfoProvider;
import me.lucko.spark.common.sampler.ThreadDumper;
import me.lucko.spark.common.tick.TickHook;
import me.lucko.spark.common.tick.TickReporter;
import me.lucko.spark.forge.ForgeCommandSender;
import me.lucko.spark.forge.ForgePlatformInfo;
import me.lucko.spark.forge.ForgeSparkMod;
import me.lucko.spark.forge.ForgeTickHook;
import me.lucko.spark.forge.ForgeTickReporter;
import me.lucko.spark.forge.ForgeWorldInfoProvider;

import me.lucko.spark.forge.mixin.MinecraftAccessorMixin;
import net.minecraft.client.Minecraft;
import net.minecraft.command.ICommand;
import net.minecraft.command.ICommandSender;
import net.minecraft.network.NetworkManager;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.client.ClientCommandHandler;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.common.network.FMLNetworkEvent;
import org.lwjgl.opengl.GL11;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

public class ForgeClientSparkPlugin extends ForgeSparkPlugin implements ICommand {

    public static void register(ForgeSparkMod mod) {
        captureGpuMetadata();
        ForgeClientSparkPlugin plugin = new ForgeClientSparkPlugin(mod, Minecraft.getMinecraft());
        plugin.enable();
        MinecraftForge.EVENT_BUS.register(plugin);
        ClientCommandHandler.instance.registerCommand(plugin);
    }

    private final Minecraft minecraft;
    private final ThreadDumper gameThreadDumper;
    private volatile NetworkManager connection;
    private HealthModule health;

    @Override
    public ThreadDumper getDefaultThreadDumper() {
        return this.gameThreadDumper;
    }

    public ForgeClientSparkPlugin(ForgeSparkMod mod, Minecraft minecraft) {
        super(mod);
        this.minecraft = minecraft;
        this.gameThreadDumper = new ThreadDumper.Specific(((MinecraftAccessorMixin)minecraft).getThread());
    }

    static MetadataProvider queryGpuMetadata() {
        JsonObject gpu = new JsonObject();
        try {
            addGlString(gpu, "Renderer", GL11.GL_RENDERER);
            addGlString(gpu, "Vendor", GL11.GL_VENDOR);
            addGlString(gpu, "OpenGL version", GL11.GL_VERSION);
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
        if (gpu.size() == 0) {
            return null;
        }
        Map<String, JsonElement> metadata = Collections.singletonMap("GPU", gpu);
        return () -> metadata;
    }

    private static void addGlString(JsonObject gpu, String key, int parameter) {
        String value = GL11.glGetString(parameter);
        if (value != null && !value.isEmpty()) {
            gpu.addProperty(key, value);
        }
    }

    @SubscribeEvent
    public synchronized void onConnect(FMLNetworkEvent.ClientConnectedToServerEvent event) {
        setConnection(event.getManager());
    }

    @SubscribeEvent
    public synchronized void onDisconnect(FMLNetworkEvent.ClientDisconnectionFromServerEvent event) {
        if (this.connection == event.getManager()) {
            setConnection(null);
        }
    }

    private void setConnection(NetworkManager connection) {
        if (this.health != null) {
            this.health.stopDashboards();
            this.health = null;
        }
        this.platform.getMetrics().resetWorld(connection != null);
        this.connection = connection;
    }

    private final class ClientCommandSender extends ForgeCommandSender implements HealthModule.DashboardSender {
        private final NetworkManager session = ForgeClientSparkPlugin.this.connection;

        private ClientCommandSender(ICommandSender sender) {
            super(sender, ForgeClientSparkPlugin.this);
        }

        @Override
        public boolean bindDashboards(HealthModule module) {
            synchronized (ForgeClientSparkPlugin.this) {
                if (this.session == null || this.session != connection) {
                    return false;
                }
                health = module;
                return true;
            }
        }
    }

    @Override
    public void execute(MinecraftServer server, ICommandSender sender, String[] args) {
        String[] proc = processArgs(args, false);

        this.platform.executeCommand(new ClientCommandSender(sender), proc);
    }

    @Override
    public List<String> getTabCompletions(MinecraftServer server, ICommandSender sender, String[] args, BlockPos pos) {
        String[] proc = processArgs(args, true);

        return generateSuggestions(new ForgeCommandSender(sender, this), proc);
    }

    @Override
    public boolean hasPermission(ICommandSender sender, String permission) {
        return true;
    }

    @Override
    public Stream<ForgeCommandSender> getCommandSenders() {
        ICommandSender player = this.minecraft.player;
        return player == null ? Stream.empty() : Stream.of(new ClientCommandSender(player));
    }

    @Override
    public void executeSync(Runnable task) {
        this.minecraft.addScheduledTask(task);
    }

    @Override
    public TickHook createTickHook() {
        return new ForgeTickHook(TickEvent.Type.CLIENT);
    }

    @Override
    public TickReporter createTickReporter() {
        return new ForgeTickReporter(TickEvent.Type.CLIENT);
    }

    @Override
    public WorldInfoProvider createWorldInfoProvider() {
        return new ForgeWorldInfoProvider.Client(this.minecraft);
    }

    @Override
    public PlatformInfo getPlatformInfo() {
        return new ForgePlatformInfo(PlatformInfo.Type.CLIENT);
    }

    @Override
    public String getCommandName() {
        return "sparkc";
    }

    @Override
    public String getName() {
        return getCommandName();
    }

    @Override
    public String getUsage(ICommandSender iCommandSender) {
        return "/" + getCommandName();
    }

    @Override
    public List<String> getAliases() {
        return Collections.singletonList(getCommandName());
    }

    @Override
    public boolean checkPermission(MinecraftServer minecraftServer, ICommandSender sender) {
        return this.platform.hasPermissionForAnyCommand(new ForgeCommandSender(sender, this));
    }

    @Override
    public boolean isUsernameIndex(String[] strings, int i) {
        return false;
    }

    @Override
    public int compareTo(ICommand o) {
        return getCommandName().compareTo(o.getName());
    }
}