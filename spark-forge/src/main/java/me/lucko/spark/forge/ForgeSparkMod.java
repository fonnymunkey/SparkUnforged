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

package me.lucko.spark.forge;

import me.lucko.spark.forge.plugin.ForgeClientSparkPlugin;
import me.lucko.spark.forge.plugin.ForgeLoadingSparkPlugin;
import me.lucko.spark.forge.plugin.ForgeServerSparkPlugin;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.server.ServerAboutToStartEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.IExtensionPoint;
import net.minecraftforge.fml.ModContainer;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLPaths;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;

@Mod(
        modid = "spark",
        name = "Spark Unforged",
        version = "@version@",
        acceptableRemoteVersions = "*"
)
public class ForgeSparkMod {

    private final ModContainer container;
    private final Path configDirectory;

    public ForgeSparkMod(FMLJavaModLoadingContext ctx) {
        this.container = ctx.getContainer();
        this.configDirectory = FMLPaths.CONFIGDIR.get().resolve(this.container.getModId());

        ctx.getModEventBus().addListener(this::clientInit);
        ctx.registerDisplayTest(IExtensionPoint.DisplayTest.IGNORE_ALL_VERSION);

        MinecraftForge.EVENT_BUS.register(this);
    }

    public static Path getConfigDirectory() {
        return configDirectory;
    }

    public void clientInit(FMLClientSetupEvent e) {
        ForgeClientSparkPlugin.register(this, e);
    }

    @SubscribeEvent
    public void serverInit(ServerAboutToStartEvent e) {
        ForgeServerSparkPlugin.register(this, e);
    }

    public Path getConfigDirectory() {
        return this.configDirectory;
    }

    @Mod.EventHandler
    public void serverInit(FMLServerStartingEvent e) {
        this.activeServerPlugin = ForgeServerSparkPlugin.register(this, e);
    }

    @Mod.EventHandler
    public void serverStop(FMLServerStoppingEvent e) {
        if(this.activeServerPlugin != null) {
            this.activeServerPlugin.disable();
            this.activeServerPlugin = null;
        }
    }

    public static void startLoadingPlugin() {
        activeLoadingPlugin = ForgeLoadingSparkPlugin.register();
        //Register first to init config, then check for enable/disable
        if(!ForgeSparkMod.getActiveLoadingPlugin().getPlatform().getConfiguration().getOrSaveBoolean("loadingProfiler_ENABLED", false)) {
            activeLoadingPlugin.disable();
            activeLoadingPlugin = null;
        }
    }

    public static ForgeLoadingSparkPlugin getActiveLoadingPlugin() {
        return activeLoadingPlugin;
    }

    public static void endLoadingPlugin() {
        if(activeLoadingPlugin != null) {
            ForgeLoadingSamplerModule.clearHangingSamplers(ForgeSparkMod.getActiveLoadingPlugin());
            activeLoadingPlugin.disable();
            activeLoadingPlugin = null;
        }
    }
}