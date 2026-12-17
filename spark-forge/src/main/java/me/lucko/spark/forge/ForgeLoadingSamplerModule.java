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

package me.lucko.spark.forge;

import com.google.common.collect.ImmutableSet;
import me.lucko.spark.common.SparkPlatform;
import me.lucko.spark.common.SparkPlugin;
import me.lucko.spark.common.command.modules.SamplerModule;
import me.lucko.spark.common.command.sender.CommandSender;
import me.lucko.spark.common.sampler.Sampler;
import me.lucko.spark.common.sampler.SamplerBuilder;
import me.lucko.spark.common.sampler.SamplerMode;
import me.lucko.spark.common.sampler.ThreadDumper;
import me.lucko.spark.common.sampler.ThreadGrouper;
import me.lucko.spark.common.sampler.java.MergeStrategy;
import me.lucko.spark.common.sampler.source.ClassSourceLookup;
import me.lucko.spark.common.util.config.Configuration;
import me.lucko.spark.forge.mixin.StateEnum;
import net.minecraftforge.fml.relauncher.FMLLaunchHandler;
import net.minecraftforge.fml.relauncher.Side;

import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.Map;
import java.util.logging.Level;
import java.util.regex.Pattern;

public class ForgeLoadingSamplerModule {

    private static final String OPTION_ENGINE = "loadingProfiler_Option_Engine";
    private static final String OPTION_INTERVAL = "loadingProfiler_Option_Interval";
    private static final String OPTION_IGNORE_SLEEPING = "loadingProfiler_Option_IgnoreSleeping";
    private static final String OPTION_IGNORE_NATIVE = "loadingProfiler_Option_IgnoreNative";
    private static final String OPTION_THREAD_GROUPER = "loadingProfiler_Option_ThreadGrouper";
    private static final String OPTION_THREAD_DUMPER = "loadingProfiler_Option_AllThread";
    private static final String OPTION_ALLOC = "loadingProfiler_Option_MemAlloc";
    private static final String OPTION_ALLOC_INTERVAL = "loadingProfiler_Option_MemAllocInterval";

    //Realistically there shouldn't be any more than 2 running at one time
    private static final Map<StateEnum, Sampler> activeSamplers = new HashMap<>();

    private static ThreadDumper getThreadDumper(SparkPlugin plugin, Configuration config, StateEnum state) {
        if (config.getOrSaveBoolean(OPTION_THREAD_DUMPER, false)) {
            return ThreadDumper.ALL;
        }
        if ((state == StateEnum.GAME_LOAD || state == StateEnum.COREMOD) && FMLLaunchHandler.side() == Side.SERVER) {
            return new ThreadDumper.Regex(ImmutableSet.of(Pattern.quote(Thread.currentThread().getName()), "Server thread"));
        }
        return plugin.getDefaultThreadDumper();
    }

    /**
     * Attempts to start a new sampler based on the given FMLState
     *
     * @param plugin active plugin
     * @param platform active platform
     * @param state FMLState of sampler
     */
    public static void startForState(SparkPlugin plugin, SparkPlatform platform, StateEnum state) {
        if (activeSamplers.containsKey(state)) {
            plugin.log(Level.WARNING, "Loading Profiler attempted to start a duplicate sampler for state: " + state.getValue());
            return;
        }

        Configuration config = platform.getConfiguration();
        boolean memAlloc = config.getOrSaveBoolean(OPTION_ALLOC, false);
        SamplerMode mode = memAlloc ? SamplerMode.ALLOCATION : SamplerMode.EXECUTION;
        int interval = config.getOrSaveInteger(memAlloc ? OPTION_ALLOC_INTERVAL : OPTION_INTERVAL, (int) mode.defaultInterval());
        boolean useAsync = config.getOrSaveString(OPTION_ENGINE, "async").equals("async");
        boolean ignoreSleeping = config.getOrSaveBoolean(OPTION_IGNORE_SLEEPING, true);
        boolean ignoreNative = config.getOrSaveBoolean(OPTION_IGNORE_NATIVE, false);

        Sampler sampler;
        try {
            sampler = new SamplerBuilder()
                    .mode(mode)
                    .samplingInterval(interval > 0 ? interval : mode.defaultInterval())
                    .forceJavaSampler(!memAlloc && !useAsync)
                    .ignoreSleeping(!memAlloc && ignoreSleeping)
                    .ignoreNative(ignoreNative)
                    .threadGrouper(ThreadGrouper.parseConfigSetting(config.getOrSaveString(OPTION_THREAD_GROUPER, "by-pool")))
                    .threadDumper(getThreadDumper(plugin, config, state))
                    .start(platform);
        } catch (UnsupportedOperationException | IllegalStateException | IllegalArgumentException | UncheckedIOException e) {
            plugin.log(Level.WARNING, "Skipping " + mode + " profiling for loading stage " + state.getValue() + ": " + e.getMessage());
            return;
        }

        activeSamplers.put(state, sampler);
        plugin.log(Level.INFO, "Loading Profiler has started sampling for loading stage: " + state.getValue());
        sampler.getFuture().whenCompleteAsync((s, throwable) -> {
            if (throwable != null) {
                plugin.log(Level.WARNING, "Loading Profiler sampler failed unexpectedly for state: " + state.getValue(), throwable);
            }
        });
    }

    /**
     * Stops the active sampler for the given state and saves to file
     *
     * @param plugin active plugin
     * @param platform active platform
     * @param state FMLState of sampler
     */
    public static void stopForState(SparkPlugin plugin, SparkPlatform platform, StateEnum state) {
        Sampler sampler = activeSamplers.remove(state);
        if(sampler != null) {
            sampler.stop(false);
            plugin.executeAsync(() -> {
                plugin.log(Level.INFO, "Loading Profiler has stopped profiling for loading state: " + state.getValue() + ", saving results, please wait...");
                SamplerModule.handleManualSaveFile(
                        platform,
                        sampler,
                        new Sampler.ExportProps()
                                .creator(new CommandSender.Data("LoadingProfiler", null))
                                .mergeStrategy(MergeStrategy.SAME_METHOD)
                                .classSourceLookup(() -> ClassSourceLookup.create(platform)),
                        "forgeloading_" + state.getValue() + "_" + (FMLLaunchHandler.side() == Side.CLIENT ? "client" : "server") + (sampler.getMode() == SamplerMode.ALLOCATION ? "_memalloc" : "")
                );
            });
        }
    }

    /**
     * Iterates StateEnum values and ensures the samplers are all stopped
     *
     * @param plugin active plugin
     */
    public static void clearHangingSamplers(SparkPlugin plugin) {
        for(StateEnum state : StateEnum.values()) {
            Sampler sample = activeSamplers.remove(state);
            if(sample != null) {
                sample.stop(true);
                plugin.log(Level.WARNING, "Loading Profiler detected hanging sampler for state: " + state.getValue() + ", clearing");
            }
        }
    }
}