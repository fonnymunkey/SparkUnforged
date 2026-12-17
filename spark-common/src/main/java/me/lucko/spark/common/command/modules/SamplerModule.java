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

package me.lucko.spark.common.command.modules;

import com.google.common.collect.Iterables;

import me.lucko.spark.common.SparkPlatform;
import me.lucko.spark.common.activitylog.Activity;
import me.lucko.spark.common.command.Arguments;
import me.lucko.spark.common.command.Command;
import me.lucko.spark.common.command.CommandModule;
import me.lucko.spark.common.command.CommandResponseHandler;
import me.lucko.spark.common.command.sender.CommandSender;
import me.lucko.spark.common.command.tabcomplete.CompletionSupplier;
import me.lucko.spark.common.command.tabcomplete.TabCompleter;
import me.lucko.spark.common.sampler.Sampler;
import me.lucko.spark.common.sampler.SamplerBuilder;
import me.lucko.spark.common.sampler.SamplerMode;
import me.lucko.spark.common.sampler.ThreadDumper;
import me.lucko.spark.common.sampler.ThreadGrouper;
import me.lucko.spark.common.sampler.async.AsyncSampler;
import me.lucko.spark.common.sampler.java.MergeStrategy;
import me.lucko.spark.common.sampler.source.ClassSourceLookup;
import me.lucko.spark.common.tick.TickHook;
import me.lucko.spark.common.util.FormatUtil;
import me.lucko.spark.common.util.MediaTypes;
import me.lucko.spark.common.ws.ViewerSocket;
import me.lucko.spark.proto.SparkSamplerProtos;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;

import static net.kyori.adventure.text.Component.empty;
import static net.kyori.adventure.text.Component.space;
import static net.kyori.adventure.text.Component.text;
import static net.kyori.adventure.text.format.NamedTextColor.DARK_GRAY;
import static net.kyori.adventure.text.format.NamedTextColor.GOLD;
import static net.kyori.adventure.text.format.NamedTextColor.GRAY;
import static net.kyori.adventure.text.format.NamedTextColor.RED;
import static net.kyori.adventure.text.format.NamedTextColor.WHITE;

public class SamplerModule implements CommandModule {

    @Override
    public void registerCommands(Consumer<Command> consumer) {
        consumer.accept(Command.builder()
                .aliases("profiler", "sampler")
                .allowSubCommand(true)
                .argumentUsage("info", "", null)
                .argumentUsage("open", "", null)
                .argumentUsage("trust-viewer", "id", "client id")
                .argumentUsage("start", "timeout", "timeout seconds")
                .argumentUsage("start", "thread *", null)
                .argumentUsage("start", "thread", "thread name")
                .argumentUsage("start", "only-ticks-over", "tick length millis")
                .argumentUsage("start", "interval", "interval millis")
                .argumentUsage("start", "ignore-sleeping", null)
                .argumentUsage("start", "ignore-native", null)
                .argumentUsage("start", "alloc", null)
                .argumentUsage("start", "lock", null)
                .argumentUsage("stop", "", null)
                .argumentUsage("cancel", "", null)
                .executor(this::profiler)
                .tabCompleter((platform, sender, arguments) -> {
                    List<String> opts = Collections.emptyList();

                    if (arguments.size() > 0) {
                        String subCommand = arguments.get(0);
                        if (subCommand.equals("stop") || subCommand.equals("upload")) {
                            opts = new ArrayList<>(Arrays.asList("--comment", "--save-to-file"));
                            opts.removeAll(arguments);
                        }
                        if (subCommand.equals("open")) {
                            opts = new ArrayList<>(Arrays.asList("--comment", "--separate-parent-calls"));
                            opts.removeAll(arguments);
                        }
                        if (subCommand.equals("trust-viewer") && !arguments.contains("--id")) {
                            opts = Collections.singletonList("--id");
                        }
                        if (subCommand.equals("start")) {
                            opts = new ArrayList<>(Arrays.asList("--timeout", "--regex", "--combine-all",
                                    "--not-combined", "--interval", "--only-ticks-over", "--ignore-sleeping", "--ignore-native",
                                    "--force-java-sampler", "--alloc", "--alloc-live-only", "--lock"));
                            opts.removeAll(arguments);
                            opts.add("--thread"); // allowed multiple times
                        }
                    }

                    return TabCompleter.create()
                            .at(0, CompletionSupplier.startsWith(Arrays.asList("info", "start", "open", "trust-viewer", "stop", "cancel")))
                            .from(1, CompletionSupplier.startsWith(opts))
                            .complete(arguments);
                })
                .build()
        );
    }

    private void profiler(SparkPlatform platform, CommandSender sender, CommandResponseHandler resp, Arguments arguments) {
        String subCommand = arguments.subCommand() == null ? "" : arguments.subCommand();

        if (subCommand.equals("info") || arguments.boolFlag("info")) {
            profilerInfo(platform, resp);
            return;
        }

        if (subCommand.equals("open") || arguments.boolFlag("open")) {
            profilerOpen(platform, resp, arguments);
            return;
        }

        if (subCommand.equals("trust-viewer") || arguments.boolFlag("trust-viewer")) {
            profilerTrustViewer(platform, resp, arguments);
            return;
        }

        if (subCommand.equals("cancel") || arguments.boolFlag("cancel")) {
            profilerCancel(platform, resp);
            return;
        }

        if (subCommand.equals("stop") || subCommand.equals("upload") || arguments.boolFlag("stop") || arguments.boolFlag("upload")) {
            profilerStop(platform, sender, resp, arguments);
            return;
        }

        if (subCommand.equals("start") || arguments.boolFlag("start")) {
            profilerStart(platform, sender, resp, arguments);
            return;
        }

        if (arguments.raw().isEmpty()) {
            profilerInfo(platform, resp);
        } else {
            profilerStart(platform, sender, resp, arguments);
        }
    }

    private void profilerStart(SparkPlatform platform, CommandSender sender, CommandResponseHandler resp, Arguments arguments) {
        boolean allocLiveOnly = arguments.boolFlag("alloc-live-only");
        boolean alloc = arguments.boolFlag("alloc") || allocLiveOnly;
        boolean lock = arguments.boolFlag("lock");
        if (lock && alloc) {
            resp.replyPrefixed(text("The --lock flag cannot be used with --alloc or --alloc-live-only.", RED));
            return;
        }

        Sampler previousSampler = platform.getSamplerContainer().getActiveSampler();
        if (previousSampler != null && !previousSampler.isRunningInBackground()) {
            profilerInfo(platform, resp);
            return;
        }

        int timeoutSeconds = arguments.intFlag("timeout");
        if (timeoutSeconds != -1 && timeoutSeconds <= 10) {
            resp.replyPrefixed(text("The specified timeout is not long enough for accurate results to be formed. " +
                    "Please choose a value greater than 10.", RED));
            return;
        }

        if (timeoutSeconds != -1 && timeoutSeconds < 30) {
            resp.replyPrefixed(text("The accuracy of the output will significantly improve when the profiler is able to run for longer periods. " +
                    "Consider setting a timeout value over 30 seconds."));
        }

        SamplerMode mode = alloc ? SamplerMode.ALLOCATION : lock ? SamplerMode.LOCK : SamplerMode.EXECUTION;

        double interval = arguments.doubleFlag("interval");
        if (interval <= 0) {
            interval = mode.defaultInterval();
        }

        boolean ignoreSleeping = arguments.boolFlag("ignore-sleeping");
        boolean ignoreNative = arguments.boolFlag("ignore-native");
        boolean forceJavaSampler = arguments.boolFlag("force-java-sampler");

        Set<String> threads = arguments.stringFlag("thread");
        ThreadDumper threadDumper;
        if (threads.isEmpty()) {
            // use the server thread
            threadDumper = platform.getPlugin().getDefaultThreadDumper();
        } else if (threads.contains("*")) {
            threadDumper = ThreadDumper.ALL;
        } else {
            if (arguments.boolFlag("regex")) {
                threadDumper = new ThreadDumper.Regex(threads);
            } else {
                // specific matches
                threadDumper = new ThreadDumper.Specific(threads);
            }
        }

        Supplier<ThreadGrouper> threadGrouper;
        if (arguments.boolFlag("combine-all")) {
            threadGrouper = ThreadGrouper.AS_ONE;
        } else if (arguments.boolFlag("not-combined")) {
            threadGrouper = ThreadGrouper.BY_NAME;
        } else {
            threadGrouper = ThreadGrouper.BY_POOL;
        }

        int ticksOver = arguments.intFlag("only-ticks-over");
        TickHook tickHook = null;
        if (ticksOver != -1) {
            tickHook = platform.getTickHook();
            if (tickHook == null) {
                resp.replyPrefixed(text("Tick counting is not supported!", RED));
                return;
            }
        }

        SamplerBuilder builder = new SamplerBuilder();
        builder.mode(mode);
        builder.threadDumper(threadDumper);
        builder.threadGrouper(threadGrouper);
        if (timeoutSeconds != -1) {
            builder.completeAfter(timeoutSeconds, TimeUnit.SECONDS);
        }
        builder.samplingInterval(interval);
        builder.ignoreSleeping(ignoreSleeping);
        builder.ignoreNative(ignoreNative);
        builder.forceJavaSampler(forceJavaSampler);
        builder.allocLiveOnly(allocLiveOnly);
        if (ticksOver != -1) {
            builder.ticksOver(ticksOver, tickHook);
        }

        Sampler sampler;
        try {
            sampler = builder.build(platform);
            if (previousSampler != null) {
                resp.replyPrefixed(text("Stopping the background profiler before starting... please wait"));
                platform.getSamplerContainer().stopActiveSampler(true);
            }
            resp.broadcastPrefixed(text("Starting a new profiler, please wait..."));
            sampler.start();
        } catch (UnsupportedOperationException | IllegalStateException | IllegalArgumentException | UncheckedIOException e) {
            resp.replyPrefixed(text(e.getMessage(), RED));
            if (previousSampler != null && platform.getSamplerContainer().getActiveSampler() == null) {
                try {
                    platform.getBackgroundSamplerManager().restartBackgroundSampler();
                } catch (RuntimeException restartFailure) {
                    platform.getPlugin().log(Level.WARNING, "Unable to restart the background profiler", restartFailure);
                }
            }
            return;
        }

        platform.getSamplerContainer().setActiveSampler(sampler);

        resp.broadcastPrefixed(text()
                .append(text((alloc ? "Allocation Profiler" : lock ? "Lock Profiler" : "Profiler") + " is now running!", GOLD))
                .append(space())
                .append(text("(" + (sampler instanceof AsyncSampler ? "async" : "built-in java") + ")", DARK_GRAY))
                .build()
        );

        if (timeoutSeconds == -1) {
            resp.broadcastPrefixed(text("It will run in the background until it is stopped by an admin."));
            resp.broadcastPrefixed(text("To stop the profiler and upload the results, run:"));
            resp.broadcastPrefixed(cmdPrompt("/" + platform.getPlugin().getCommandName() + " profiler stop"));
            if (sampler.supportsLiveViewer()) {
                resp.broadcastPrefixed(text("To view the profiler while it's running, run:"));
                resp.broadcastPrefixed(cmdPrompt("/" + platform.getPlugin().getCommandName() + " profiler open"));
            }
        } else {
            resp.broadcastPrefixed(text("The results will be automatically returned after the profiler has been running for " + FormatUtil.formatSeconds(timeoutSeconds) + "."));
        }

        CompletableFuture<Sampler> future = sampler.getFuture();

        // send message if profiling fails
        future.whenCompleteAsync((s, throwable) -> {
            if (throwable != null) {
                resp.broadcastPrefixed(text("Profiler operation failed unexpectedly. Error: " + throwable, RED));
                platform.getPlugin().log(Level.SEVERE, "Profiler operation failed unexpectedly", throwable);
            }
        });

        // set activeSampler to null when complete.
        sampler.getFuture().whenCompleteAsync((s, throwable) -> platform.getSamplerContainer().unsetActiveSampler(s));

        // await the result
        if (timeoutSeconds != -1) {
            Sampler.ExportProps exportProps = getExportProps(platform, resp, arguments);
            boolean saveToFile = arguments.boolFlag("save-to-file");
            future.thenAcceptAsync(s -> {
                resp.broadcastPrefixed(text("The active profiler has completed! Uploading results..."));
                handleUpload(platform, resp, s, exportProps, saveToFile);
            });
        }
    }

    private void profilerInfo(SparkPlatform platform, CommandResponseHandler resp) {
        Sampler sampler = platform.getSamplerContainer().getActiveSampler();
        if (sampler == null) {
            resp.replyPrefixed(text("The profiler isn't running!"));
            resp.replyPrefixed(text("To start a new one, run:"));
            resp.replyPrefixed(cmdPrompt("/" + platform.getPlugin().getCommandName() + " profiler start"));
        } else {
            resp.replyPrefixed(text("Profiler is already running!", GOLD));

            long runningTime = (System.currentTimeMillis() - sampler.getStartTime()) / 1000L;

            if (sampler.isRunningInBackground()) {
                resp.replyPrefixed(text()
                        .append(text("It was started "))
                        .append(text("automatically", WHITE))
                        .append(text(" when spark enabled and has been running in the background for " + FormatUtil.formatSeconds(runningTime) + "."))
                        .build()
                );
            } else {
                resp.replyPrefixed(text("So far, it has profiled for " + FormatUtil.formatSeconds(runningTime) + "."));
            }

            if (sampler.supportsLiveViewer()) {
                resp.replyPrefixed(text("To view the profiler while it's running, run:"));
                resp.replyPrefixed(cmdPrompt("/" + platform.getPlugin().getCommandName() + " profiler open"));
            }

            long timeout = sampler.getAutoEndTime();
            if (timeout == -1) {
                resp.replyPrefixed(text("To stop the profiler and upload the results, run:"));
                resp.replyPrefixed(cmdPrompt("/" + platform.getPlugin().getCommandName() + " profiler stop"));
            } else {
                long timeoutDiff = (timeout - System.currentTimeMillis()) / 1000L;
                resp.replyPrefixed(text("It is due to complete automatically and upload results in " + FormatUtil.formatSeconds(timeoutDiff) + "."));
            }

            resp.replyPrefixed(text("To cancel the profiler without uploading the results, run:"));
            resp.replyPrefixed(cmdPrompt("/" + platform.getPlugin().getCommandName() + " profiler cancel"));
        }
    }

    private void profilerOpen(SparkPlatform platform, CommandResponseHandler resp, Arguments arguments) {
        Sampler sampler = platform.getSamplerContainer().getActiveSampler();
        if (sampler == null) {
            resp.replyPrefixed(text("The profiler isn't running!"));
            resp.replyPrefixed(text("To start a new one, run:"));
            resp.replyPrefixed(cmdPrompt("/" + platform.getPlugin().getCommandName() + " profiler start"));
            return;
        }

        if (!sampler.supportsLiveViewer()) {
            resp.replyPrefixed(text("Live-only allocation samples are available only after the profiler stops.", RED));
            return;
        }

        handleOpen(platform, resp, sampler, getExportProps(platform, resp, arguments));
    }

    private void profilerTrustViewer(SparkPlatform platform, CommandResponseHandler resp, Arguments arguments) {
        Set<String> ids = arguments.stringFlag("id");
        if (ids.isEmpty()) {
            resp.replyPrefixed(text("Please provide a client id with '--id <client id>'."));
            return;
        }

        Sampler sampler = platform.getSamplerContainer().getActiveSampler();
        for (String id : ids) {
            if (sampler != null && sampler.trustViewer(id)) {
                resp.replyPrefixed(text("Client connected to the viewer using id '" + id + "' is now trusted."));
            } else {
                resp.replyPrefixed(text("Unable to find pending client with id '" + id + "'."));
            }
        }
    }

    private void profilerCancel(SparkPlatform platform, CommandResponseHandler resp) {
        Sampler sampler = platform.getSamplerContainer().getActiveSampler();
        if (sampler == null) {
            resp.replyPrefixed(text("There isn't an active profiler running."));
        } else {
            platform.getSamplerContainer().stopActiveSampler(true);
            resp.broadcastPrefixed(text("Profiler has been cancelled.", GOLD));
        }
    }

    private void profilerStop(SparkPlatform platform, CommandSender sender, CommandResponseHandler resp, Arguments arguments) {
        Sampler sampler = platform.getSamplerContainer().getActiveSampler();

        if (sampler == null) {
            resp.replyPrefixed(text("There isn't an active profiler running."));
        } else {
            platform.getSamplerContainer().unsetActiveSampler(sampler);
            sampler.stop(false);

            boolean saveToFile = arguments.boolFlag("save-to-file");
            if (saveToFile) {
                resp.broadcastPrefixed(text("Stopping the profiler & saving results, please wait..."));
            } else {
                resp.broadcastPrefixed(text("Stopping the profiler & uploading results, please wait..."));
            }

            Sampler.ExportProps exportProps = getExportProps(platform, resp, arguments);
            handleUpload(platform, resp, sampler, exportProps, saveToFile);

            // if the previous sampler was running in the background, create a new one
            if (platform.getBackgroundSamplerManager().restartBackgroundSampler()) {
                resp.broadcastPrefixed(text()
                        .append(text("Restarted the background profiler. "))
                        .append(text("(If you don't want this to happen, run: /" + platform.getPlugin().getCommandName() + " profiler cancel)", DARK_GRAY))
                        .build()
                );
            }
        }
    }

    private void handleUpload(SparkPlatform platform, CommandResponseHandler resp, Sampler sampler, Sampler.ExportProps exportProps, boolean saveToFileFlag) {
        SparkSamplerProtos.SamplerData output = sampler.toProto(platform, exportProps);

        boolean saveToFile = false;
        if (saveToFileFlag) {
            saveToFile = true;
        } else {
            try {
                String key = platform.getBytebinClient().postContent(output, MediaTypes.SPARK_SAMPLER_MEDIA_TYPE).key();
                String url = platform.getViewerUrl() + key;

                resp.broadcastPrefixed(text("Profiler stopped & upload complete!", GOLD));
                resp.broadcast(text()
                        .content(url)
                        .color(GRAY)
                        .clickEvent(ClickEvent.openUrl(url))
                        .build()
                );

                platform.getActivityLog().addToLog(Activity.urlActivity(resp.senderData(), System.currentTimeMillis(), "Profiler", url));
            } catch (Exception e) {
                resp.broadcastPrefixed(text("An error occurred whilst uploading the results. Attempting to save to disk instead.", RED));
                platform.getPlugin().log(Level.WARNING, "Error whilst uploading profiler results", e);
                saveToFile = true;
            }
        }

        if (saveToFile) {
            try {
                Path file = platform.resolveSaveFile("profile", "sparkprofile");
                Files.write(file, output.toByteArray());

                resp.broadcastPrefixed(text("Profiler stopped & save complete!", GOLD));
                resp.broadcastPrefixed(text("Data has been written to: " + file));
                resp.broadcastPrefixed(text("You can view the profile file using the web app @ " + platform.getViewerUrl(), GRAY));

                platform.getActivityLog().addToLog(Activity.fileActivity(resp.senderData(), System.currentTimeMillis(), "Profiler", file.toString()));
            } catch (IOException e) {
                resp.broadcastPrefixed(text("An error occurred whilst saving the data.", RED));
                platform.getPlugin().log(Level.WARNING, "Error whilst saving profiler results", e);
            }
        }
    }

    /**
     * Manually save a sample with a given prefix
     *
     * @param platform active platform
     * @param sampler target sampler
     * @param exportProps sampler export properties
     * @param prefix save file prefix
     */
    public static void handleManualSaveFile(SparkPlatform platform, Sampler sampler, Sampler.ExportProps exportProps, String prefix) {
        SparkSamplerProtos.SamplerData output = sampler.toProto(platform, exportProps);
        try {
            Path file = platform.resolveSaveFile(prefix, "sparkprofile");
            Files.write(file, output.toByteArray());
            platform.getPlugin().log(Level.INFO, "Loading Profiler data has been saved to: " + file);
            platform.getPlugin().log(Level.INFO, "You can view the file using the web app @ " + platform.getViewerUrl());

            platform.getActivityLog().addToLog(Activity.fileActivityManual(new CommandSender.Data("LoadingProfiler", null), System.currentTimeMillis(), "Loading", file.toString()));
        } catch (IOException e) {
            platform.getPlugin().log(Level.WARNING, "Loading Profiler has encountered an error while saving data: " + prefix, e);
        }
    }

    private void handleOpen(SparkPlatform platform, CommandResponseHandler resp, Sampler sampler, Sampler.ExportProps exportProps) {
        ViewerSocket socket = null;
        try {
            socket = new ViewerSocket(platform, exportProps);
            String url = platform.getViewerUrl() + socket.upload(sampler);
            sampler.attachSocket(socket);

            resp.broadcastPrefixed(text("Profiler live viewer:", GOLD));
            resp.broadcast(text()
                    .content(url)
                    .color(GRAY)
                    .clickEvent(ClickEvent.openUrl(url))
                    .build()
            );

            String cmd = "/" + platform.getPlugin().getCommandName() + " profiler stop";
            resp.broadcast(empty());
            resp.broadcast(text()
                    .append(text("(NOTE: this link is temporary and will expire after a short period of time. " +
                            "If you need a link to share with other people (e.g. in a bug report), please use ", GRAY))
                    .append(text()
                            .content(cmd)
                            .color(WHITE)
                            .clickEvent(ClickEvent.runCommand(cmd))
                            .build()
                    )
                    .append(text(" instead.)", GRAY))
                    .build()
            );

            platform.getActivityLog().addToLog(Activity.urlActivity(resp.senderData(), System.currentTimeMillis(), "Profiler (live)", url));
        } catch (Exception e) {
            if (socket != null) {
                socket.close();
            }
            resp.replyPrefixed(text("An error occurred whilst opening the live profiler.", RED));
            platform.getPlugin().log(Level.WARNING, "Error whilst opening live profiler", e);
        }
    }

    private Sampler.ExportProps getExportProps(SparkPlatform platform, CommandResponseHandler resp, Arguments arguments) {
        return new Sampler.ExportProps()
                .creator(resp.senderData())
                .comment(Iterables.getFirst(arguments.stringFlag("comment"), null))
                .mergeStrategy(arguments.boolFlag("separate-parent-calls") ? MergeStrategy.SEPARATE_PARENT_CALLS : MergeStrategy.SAME_METHOD)
                .classSourceLookup(() -> ClassSourceLookup.create(platform));
    }

    private static Component cmdPrompt(String cmd) {
        return text()
                .append(text("  "))
                .append(text()
                        .content(cmd)
                        .color(WHITE)
                        .clickEvent(ClickEvent.runCommand(cmd))
                        .build()
                )
                .build();
    }
}
