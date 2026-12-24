/*
 * Copyright (c) 2026 by Naohide Sano, All rights reserved.
 *
 * Programmed by Naohide Sano
 */

package vavi.sound.sampled.vst;

import java.io.File;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.sun.jna.Platform;
import vavi.sound.vst.Cocoa;
import vavi.sound.vst.HostedPlugin;
import vavi.sound.vst.InstalledPlugin;

import static java.lang.System.getLogger;


/**
 * Plug-ins in a row, stereo in and stereo out.
 *
 * @author <a href="mailto:umjammer@gmail.com">Naohide Sano</a> (nsano)
 * @version 0.00 2026-12-24 nsano initial version <br>
 */
final class VstEffectChain implements AutoCloseable {

    private static final Logger logger = getLogger(VstEffectChain.class.getName());

    static final int CHANNELS = 2;

    /**
     * One effect of a chain.
     *
     * @param plugin the name of an installed plug-in, or a path
     * @param type which plug-in of a VST 3 module, null for the first
     * @param parameters values from 0 to 1, by name or index
     */
    record Spec(String plugin, String type, Map<String, Float> parameters) {

        /** @param chain see {@link VstSourceDataLine#setEffects(String)} */
        static List<Spec> parse(String chain) {
            List<Spec> result = new ArrayList<>();
            for (String each : chain.split(",")) {
                if (each.isBlank()) continue;
                int question = each.indexOf('?');
                String plugin = (question < 0 ? each : each.substring(0, question)).trim();
                int sharp = plugin.indexOf('#');
                String type = sharp < 0 ? null : plugin.substring(sharp + 1).trim();
                if (sharp >= 0) plugin = plugin.substring(0, sharp).trim();
                if (plugin.isEmpty()) throw new IllegalArgumentException("no plug-in: " + each);
                result.add(new Spec(plugin, type, question < 0 ? Map.of() : parameters(each.substring(question + 1))));
            }
            return result;
        }

        private static Map<String, Float> parameters(String assignments) {
            Map<String, Float> result = new LinkedHashMap<>();
            for (String assignment : assignments.split(";")) {
                if (assignment.isBlank()) continue;
                int equals = assignment.lastIndexOf('=');
                if (equals < 0) throw new IllegalArgumentException("not a parameter assignment: " + assignment);
                float value;
                try {
                    value = Float.parseFloat(assignment.substring(equals + 1).trim());
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("not a parameter value: " + assignment, e);
                }
                if (!(value >= 0 && value <= 1)) {
                    throw new IllegalArgumentException("a parameter value is from 0 to 1: " + assignment);
                }
                result.put(assignment.substring(0, equals).trim(), value);
            }
            return result;
        }

        private File file() {
            File file = new File(plugin);
            if (file.isAbsolute() || file.getParent() != null) {
                if (!file.exists()) throw new IllegalArgumentException("no such plug-in: " + plugin);
                return file;
            }
            return InstalledPlugin.find(plugin).map(InstalledPlugin::file).orElseThrow(() ->
                    new IllegalArgumentException("no such plug-in installed for this jvm: " + plugin));
        }
    }

    private final int blockSize;

    private final List<HostedPlugin> plugins = new ArrayList<>();

    /** what goes into each plug-in and comes out of it */
    private record Buffers(float[][] in, float[][] out) {}

    private final List<Buffers> buffers = new ArrayList<>();

    private volatile long position;

    /** VST 3 plug-ins want to be called regularly */
    private ScheduledExecutorService idler;

    private final HostedPlugin.Listener listener = new HostedPlugin.Listener() {
        @Override public void parameterChanged(HostedPlugin plugin, int index, float value) {}
        @Override public void displayChanged() {}
        @Override public void editorResized(int width, int height) {}
        @Override public long samplePosition() { return position; }
    };

    /**
     * @throws IllegalArgumentException a plug-in or a parameter does not exist
     * @throws Exception a plug-in cannot be loaded
     */
    VstEffectChain(List<Spec> specs, int sampleRate, int blockSize) throws Exception {
        this.blockSize = blockSize;
        if (specs.isEmpty()) return;
        try {
            onMain(() -> {
                for (Spec spec : specs) add(spec, sampleRate);
                return null;
            });
        } catch (Throwable t) {
            close();
            throw t;
        }
        idler = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().daemon().name("vst idle").factory());
        AtomicBoolean idling = new AtomicBoolean();
        idler.scheduleWithFixedDelay(() -> {
            if (!idling.compareAndSet(false, true)) return; // the main thread is busy
            Runnable task = () -> {
                try {
                    plugins.forEach(HostedPlugin::idle);
                } finally {
                    idling.set(false);
                }
            };
            if (Platform.isMac()) Cocoa.runOnMainThread(task); else task.run();
        }, 40, 40, TimeUnit.MILLISECONDS);
    }

    private static <T> T onMain(Callable<T> task) throws Exception {
        return Platform.isMac() ? Cocoa.callOnMainThread(task) : task.call();
    }

    private void add(Spec spec, int sampleRate) {
        HostedPlugin plugin = HostedPlugin.open(spec.file(), spec.type, sampleRate, blockSize, listener);
        plugins.add(plugin);
        if (plugin.inputs() == 0 || plugin.outputs() == 0) {
            throw new IllegalArgumentException("not an effect: " + plugin.name());
        }
        spec.parameters.forEach((key, value) -> plugin.setParameter(indexOf(plugin, key), value));
        buffers.add(new Buffers(new float[plugin.inputs()][blockSize], new float[plugin.outputs()][blockSize]));
        logger.log(Level.DEBUG, "effect: " + plugin.name() + ", " + plugin.vendor() + ", " + plugin.format());
    }

    /** @param key a name, ignoring case, or an index */
    private static int indexOf(HostedPlugin plugin, String key) {
        int count = plugin.parameterCount();
        for (int i = 0; i < count; i++) {
            if (plugin.parameterName(i).equalsIgnoreCase(key)) return i;
        }
        if (key.matches("\\d{1,9}") && Integer.parseInt(key) < count) return Integer.parseInt(key);
        throw new IllegalArgumentException("no parameter " + key + " in " + plugin.name());
    }

    List<HostedPlugin> getPlugins() {
        return List.copyOf(plugins);
    }

    /** @param samples by channel, replaced by the result. at most the block size */
    void process(float[][] samples, int frames) {
        for (int p = 0; p < buffers.size(); p++) {
            float[][] in = buffers.get(p).in;
            float[][] out = buffers.get(p).out;
            if (in.length == 1) {
                for (int i = 0; i < frames; i++) in[0][i] = (samples[0][i] + samples[1][i]) / 2;
            } else { // those beyond stereo stay silent
                for (int c = 0; c < CHANNELS; c++) System.arraycopy(samples[c], 0, in[c], 0, frames);
            }
            plugins.get(p).process(in, out, frames);
            for (int c = 0; c < CHANNELS; c++) {
                System.arraycopy(out[Math.min(c, out.length - 1)], 0, samples[c], 0, frames);
            }
        }
        position += frames;
    }

    /** {@link #process} must not be called any more */
    @Override
    public void close() {
        if (idler != null) idler.shutdown();
        if (plugins.isEmpty()) return;
        try {
            onMain(() -> {
                plugins.forEach(HostedPlugin::close);
                plugins.clear(); // an idle task may still be waiting
                return null;
            });
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            logger.log(Level.WARNING, "closing effects failed", e);
        }
    }
}
