/*
 * Copyright (c) 2026 by Naohide Sano, All rights reserved.
 *
 * Programmed by Naohide Sano
 */

package vavi.sound.vst;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import com.sun.jna.Pointer;
import org.urish.jnavst.ERect;
import org.urish.jnavst.VstHost;
import org.urish.jnavst.VstPlugin;
import vavi.sound.vst3.Vst3Host;
import vavi.sound.vst3.Vst3Module;
import vavi.sound.vst3.Vst3Plugin;


/**
 * A plug-in for an application that does not care which VST it is. Parameters go by their index
 * and are from 0 to 1.
 * <p>
 * To be used on the main thread (see {@link Cocoa#runOnMainThread}), except {@link #process}.
 *
 * @author <a href="mailto:umjammer@gmail.com">Naohide Sano</a> (nsano)
 * @version 0.00 2026-12-24 nsano initial version <br>
 */
public interface HostedPlugin {

    /** what a plug-in tells, called by any thread */
    interface Listener {
        void parameterChanged(HostedPlugin plugin, int index, float value);
        void displayChanged();
        void editorResized(int width, int height);
        long samplePosition();
    }

    record Size(int width, int height) {}

    String name();
    String vendor();
    String format();
    boolean isInstrument();
    /** may turn out not to be so when opened */
    boolean hasEditor();
    int inputs();
    int outputs();

    int parameterCount();
    String parameterName(int index);
    /** with the unit */
    String parameterDisplay(int index);
    float parameter(int index);
    void setParameter(int index, float value);

    List<String> programs();
    int program();
    void setProgram(int index);

    void midi(byte[] message);
    /** for the audio thread */
    void process(float[][] inputs, float[][] outputs, int frames);

    /** @return null when the plug-in does not say or has none */
    Size prepareEditor();
    boolean openEditor(Pointer nsView);
    /** may be different once it is open */
    Size editorSize();
    void closeEditor();
    /** to be called regularly */
    void idle();

    void close();

    /**
     * Loads a plug-in, ready to {@link #process}.
     *
     * @param file a VST 2 plug-in or a VST 3 module
     * @param name which plug-in of a module, null for the first
     * @throws IllegalArgumentException there is no plug-in of that name in the module
     */
    static HostedPlugin open(File file, String name, int sampleRate, int blockSize, Listener listener) {
        if (!Vst3Module.isModuleFile(file)) return new Vst2(file, sampleRate, blockSize, listener);
        Vst3Module module = Vst3Module.open(file);
        Vst3Module.PluginClass type = module.getClasses().stream()
                .filter(c -> name == null || c.getName().equalsIgnoreCase(name))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "no plug-in " + (name == null ? "" : name + " ") + "in " + file + ": " + module.getClasses()));
        return new Vst3(module, type, sampleRate, blockSize, listener);
    }

    /** VST 2 */
    final class Vst2 implements HostedPlugin {

        private final VstPlugin vst;

        Vst2(File file, int sampleRate, int blockSize, Listener listener) {
            vst = new VstPlugin(file, new VstHost() {
                @Override public float getSampleRate() { return sampleRate; }
                @Override public int getBlockSize() { return blockSize; }
                @Override public long getSamplePosition() { return listener.samplePosition(); }
                @Override public String getProduct() { return "vavi-sound-vst"; }
                @Override public void updateDisplay(VstPlugin plugin) { listener.displayChanged(); }

                @Override public void automate(VstPlugin plugin, int index, float value) {
                    listener.parameterChanged(Vst2.this, index, value);
                }

                @Override public boolean sizeWindow(VstPlugin plugin, int width, int height) {
                    listener.editorResized(width, height);
                    return true;
                }
            });
            vst.open();
            vst.setSampleRate(sampleRate);
            vst.setBlockSize(blockSize);
            vst.resume();
        }

        @Override public String name() { return vst.getName().isEmpty() ? vst.getFile().getName() : vst.getName(); }
        @Override public String vendor() { return vst.getVendorString(); }
        @Override public String format() { return "VST2"; }
        @Override public boolean isInstrument() { return vst.isSynth(); }
        @Override public boolean hasEditor() { return vst.hasEditor(); }
        @Override public int inputs() { return vst.getNumInputs(); }
        @Override public int outputs() { return vst.getNumOutputs(); }

        @Override public int parameterCount() { return vst.getNumParams(); }
        @Override public String parameterName(int index) { return vst.getParamName(index); }
        @Override public float parameter(int index) { return vst.getParameter(index); }
        @Override public void setParameter(int index, float value) { vst.setParameter(index, value); }

        @Override public String parameterDisplay(int index) {
            return (vst.getParamDisplay(index) + " " + vst.getParamLabel(index)).trim();
        }

        @Override public List<String> programs() {
            return IntStream.range(0, vst.getNumPrograms()).mapToObj(vst::getProgramName).toList();
        }

        @Override public int program() { return vst.getProgram(); }
        @Override public void setProgram(int index) { vst.setProgram(index); }

        @Override public void midi(byte[] message) { vst.getEventQueue().add(message, 0); }

        @Override public void process(float[][] inputs, float[][] outputs, int frames) {
            vst.processReplacing(inputs, outputs, frames);
        }

        @Override public Size prepareEditor() { return editorSize(); }
        @Override public boolean openEditor(Pointer nsView) { return vst.editOpen(nsView); }

        @Override public Size editorSize() {
            ERect rect = vst.getEditRect();
            return rect == null || rect.right <= rect.left || rect.bottom <= rect.top ? null
                    : new Size(rect.right - rect.left, rect.bottom - rect.top);
        }

        @Override public void closeEditor() { vst.editClose(); }
        @Override public void idle() { vst.editIdle(); }
        @Override public void close() { vst.close(); }
    }

    /** VST 3 */
    final class Vst3 implements HostedPlugin {

        private final Vst3Plugin vst;
        private final Listener listener;
        /** those the plug-in wants to be shown */
        private List<Vst3Plugin.Parameter> parameters;

        Vst3(Vst3Module module, Vst3Module.PluginClass type, int sampleRate, int blockSize, Listener listener) {
            this.listener = listener;
            vst = new Vst3Plugin(module, type, new Vst3Host() {
                @Override public void automate(Vst3Plugin plugin, int id, double value) {
                    if (parameters == null) return; // still in the constructor
                    for (int i = 0; i < parameters.size(); i++) {
                        if (parameters.get(i).id() == id) listener.parameterChanged(Vst3.this, i, (float) value);
                    }
                }

                @Override public void updateDisplay(Vst3Plugin plugin) {
                    readParameters();
                    listener.displayChanged();
                }

                @Override public boolean sizeWindow(Vst3Plugin plugin, int width, int height) {
                    listener.editorResized(width, height);
                    return true;
                }
            });
            readParameters();
            try {
                vst.start(sampleRate, blockSize);
            } catch (Throwable t) {
                vst.close();
                throw t;
            }
        }

        private void readParameters() {
            parameters = vst.getParameters().stream().filter(p -> !p.isHidden()).toList();
        }

        @Override public String name() { return vst.getName(); }
        @Override public String vendor() { return vst.getPluginClass().getVendor(); }
        @Override public String format() { return "VST3"; }
        @Override public boolean isInstrument() { return vst.isInstrument(); }
        @Override public boolean hasEditor() { return true; } // only known by trying
        @Override public int inputs() { return vst.getNumInputs(); }
        @Override public int outputs() { return vst.getNumOutputs(); }

        @Override public int parameterCount() { return parameters.size(); }
        @Override public String parameterName(int index) { return parameters.get(index).title(); }
        @Override public float parameter(int index) { return (float) vst.getParameter(parameters.get(index).id()); }

        @Override public String parameterDisplay(int index) {
            Vst3Plugin.Parameter p = parameters.get(index);
            return (vst.getDisplay(p.id(), vst.getParameter(p.id())) + " " + p.units()).trim();
        }

        @Override public void setParameter(int index, float value) {
            Vst3Plugin.Parameter p = parameters.get(index);
            if (p.isReadOnly()) return;
            // a switch or a list has only so many values
            double v = p.stepCount() > 0 ? Math.round(value * p.stepCount()) / (double) p.stepCount() : value;
            vst.setParameter(p.id(), v);
        }

        @Override public List<String> programs() { return new ArrayList<>(vst.getPrograms()); }
        @Override public int program() { return vst.getProgram(); }
        @Override public void setProgram(int index) { vst.setProgram(index); }

        @Override public void midi(byte[] message) { vst.sendMidi(message, 0); }

        @Override public void process(float[][] inputs, float[][] outputs, int frames) {
            vst.process(inputs, outputs, frames);
        }

        @Override public Size prepareEditor() { return sizeOf(vst.createEditor()); }
        @Override public boolean openEditor(Pointer nsView) { return vst.attachEditor(nsView); }
        @Override public Size editorSize() { return sizeOf(vst.getEditorSize()); }

        private static Size sizeOf(Vst3Plugin.Size size) {
            return size == null ? null : new Size(size.width(), size.height());
        }

        @Override public void closeEditor() { vst.closeEditor(); }
        @Override public void idle() { vst.idle(); }
        @Override public void close() { vst.close(); }
    }
}
