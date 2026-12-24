/*
 * Copyright (c) 2026 by Naohide Sano, All rights reserved.
 *
 * Programmed by Naohide Sano
 */

package vavi.sound.vst3;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

import com.sun.jna.Function;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import vavi.sound.vst3.Com.Id;
import vavi.sound.vst3.HostObjects.ComponentHandler;
import vavi.sound.vst3.HostObjects.Connection;
import vavi.sound.vst3.HostObjects.EventList;
import vavi.sound.vst3.HostObjects.ParameterChanges;
import vavi.sound.vst3.HostObjects.PlugFrame;
import vavi.sound.vst3.HostObjects.Stream;
import vavi.sound.vst3.HostObjects.ValueQueue;
import vavi.sound.vst3.Vst3Module.PluginClass;

import static java.lang.System.getLogger;


/**
 * One VST 3 plug-in.
 * <p>
 * It has two halves: the component, which processes, and the controller, which knows the parameters
 * and has the editor. They may be one object or two, and a parameter has to be told to both of
 * them, the controller at once and the component with the next block.
 * <p>
 * Everything is to be called on the main thread, except {@link #process} which is for the audio
 * thread, and {@link #idle()} has to be called there regularly.
 *
 * @author <a href="mailto:umjammer@gmail.com">Naohide Sano</a> (nsano)
 * @version 0.00 2026-12-24 nsano initial version <br>
 */
public class Vst3Plugin {

    private static final Logger logger = getLogger(Vst3Plugin.class.getName());

    // ParameterInfo::ParameterFlags
    private static final int kIsReadOnly = 1 << 1;
    private static final int kIsHidden = 1 << 4;
    private static final int kIsProgramChange = 1 << 15;

    // RestartFlags
    private static final int kReloadComponent = 1;
    private static final int kIoChanged = 1 << 1;
    private static final int kParamValuesChanged = 1 << 2;
    private static final int kLatencyChanged = 1 << 3;
    private static final int kParamTitlesChanged = 1 << 4;
    private static final int kMidiCCAssignmentChanged = 1 << 5;

    // MediaTypes, BusDirections
    private static final int kAudio = 0;
    private static final int kEvent = 1;
    private static final int kInput = 0;
    private static final int kOutput = 1;

    private static final long kStereo = 3;

    // ControllerNumbers beyond those of midi
    private static final int kAfterTouch = 128;
    private static final int kPitchBend = 129;

    private static final byte TRUE = 1;
    private static final byte FALSE = 0;

    /**
     * @param stepCount 0 for a continuous one, 1 for a switch, otherwise the number of values - 1
     */
    public record Parameter(int id, String title, String units, int stepCount, double defaultValue, int flags) {

        public boolean isReadOnly() {
            return (flags & kIsReadOnly) != 0;
        }

        public boolean isHidden() {
            return (flags & kIsHidden) != 0;
        }

        public boolean isProgramChange() {
            return (flags & kIsProgramChange) != 0;
        }
    }

    private final PluginClass pluginClass;
    private final Vst3Host host;

    private Pointer component;
    private Pointer processor;
    private Pointer controller;
    private boolean separate;
    private Pointer componentPoint;
    private Pointer controllerPoint;
    private Connection toComponent;
    private Connection toController;
    private Pointer midiMapping;

    private ComponentHandler handler;
    private PlugFrame frame;
    private Pointer view;

    private List<Parameter> parameters = List.of();

    private double sampleRate = 44100;
    private int blockSize = 512;
    private boolean active;
    private boolean closed;
    /** what the plug-in wants to be redone, which must not be in the middle of its call */
    private final AtomicInteger restart = new AtomicInteger();

    /** held while rendering, and while the buffers or the activation change */
    private final ReentrantLock processing = new ReentrantLock();

    /** the parameters to tell the component with the next block */
    private final Map<Integer, Double> edits = new LinkedHashMap<>();
    /** the parameters the component changed, to tell the controller */
    private final Map<Integer, Double> outputs = new LinkedHashMap<>();
    private record Midi(byte[] message, int offset) {}
    private final List<Midi> midi = new ArrayList<>();

    private final ParameterChanges inputChanges = new ParameterChanges();
    private final ParameterChanges outputChanges = new ParameterChanges();
    private final EventList inputEvents = new EventList();
    private final EventList outputEvents = new EventList();

    /** one kind of bus with its {@code AudioBusBuffers} and all the memory they point at */
    private static final class Buses {

        /** by bus */
        int[] channels = {};
        Memory buffers;
        Memory pointers;
        Memory samples;

        void allocate(int frames) {
            int total = 0;
            for (int c : channels) total += c;
            buffers = new Memory(Math.max(1, channels.length) * 24L);
            pointers = new Memory(Math.max(1, total) * (long) Native.POINTER_SIZE);
            samples = new Memory(Math.max(1, total) * (long) frames * Float.BYTES);
            buffers.clear();
            samples.clear();
            int channel = 0;
            for (int bus = 0; bus < channels.length; bus++) {
                buffers.setInt(bus * 24L, channels[bus]);
                buffers.setPointer(bus * 24L + 16, pointers.share(channel * (long) Native.POINTER_SIZE));
                for (int i = 0; i < channels[bus]; i++, channel++) {
                    pointers.setPointer(channel * (long) Native.POINTER_SIZE,
                            samples.share(channel * (long) frames * Float.BYTES));
                }
            }
        }

        int main() {
            return channels.length == 0 ? 0 : channels[0];
        }
    }

    private final Buses in = new Buses();
    private final Buses out = new Buses();
    private final Memory processData = new Memory(80);
    private final Memory context = new Memory(112);
    private Function process;
    private Object[] processArguments;
    private long samplePosition;

    /** creates a plug-in, not yet processing. see {@link #start} */
    public Vst3Plugin(Vst3Module module, PluginClass pluginClass, Vst3Host host) {
        this.pluginClass = pluginClass;
        this.host = host;
        try (Signals ignored = new Signals()) {
            create(module);
        } catch (Throwable t) {
            close();
            throw t;
        }
    }

    private void create(Vst3Module module) {
        component = module.createInstance(pluginClass.id, Com.IComponent);
        if (component == null) throw new Vst3Exception("cannot create " + pluginClass);
        if (Com.call(component, 3, Vst3Module.application.pointer()) != Com.kResultOk) {
            Com.release(component);
            component = null; // must not be terminated
            throw new Vst3Exception("cannot initialize " + pluginClass);
        }
        processor = Com.query(component, Com.IAudioProcessor);
        if (processor == null) throw new Vst3Exception("does not process audio: " + pluginClass);

        controller = Com.query(component, Com.IEditController);
        if (controller == null) {
            Memory cid = new Memory(Id.SIZE);
            cid.clear();
            if (Com.call(component, 5, cid) == Com.kResultOk) {
                controller = module.createInstance(Id.at(cid), Com.IEditController);
            }
            if (controller != null && Com.call(controller, 3, Vst3Module.application.pointer()) != Com.kResultOk) {
                Com.release(controller);
                controller = null;
            }
            separate = controller != null;
        }
        if (controller == null) {
            logger.log(Level.WARNING, pluginClass + " has no controller, so no parameters and no editor");
            return;
        }

        handler = new ComponentHandler(this);
        Com.call(controller, 16, handler.pointer()); // setComponentHandler
        if (separate) {
            componentPoint = Com.query(component, Com.IConnectionPoint);
            controllerPoint = Com.query(controller, Com.IConnectionPoint);
            if (componentPoint != null && controllerPoint != null) {
                toComponent = new Connection(this, componentPoint);
                toController = new Connection(this, controllerPoint);
                Com.call(componentPoint, 3, toController.pointer());
                Com.call(controllerPoint, 3, toComponent.pointer());
            }
            syncController();
        }
        midiMapping = Com.query(controller, Com.IMidiMapping);
        readParameters();
    }

    /** lets the controller know the state of the component */
    private void syncController() {
        Stream stream = new Stream(new byte[0]);
        try {
            if (Com.call(component, 13, stream.pointer()) != Com.kResultOk) return;
            stream.rewind();
            Com.call(controller, 5, stream.pointer()); // setComponentState
        } finally {
            stream.release();
        }
    }

    private void readParameters() {
        List<Parameter> result = new ArrayList<>();
        int count = Com.call(controller, 8);
        Memory info = new Memory(792);
        for (int i = 0; i < count; i++) {
            info.clear();
            if (Com.call(controller, 9, i, info) != Com.kResultOk) continue;
            result.add(new Parameter(info.getInt(0), Com.getString16(info, 4, 128), Com.getString16(info, 516, 128),
                    info.getInt(772), info.getDouble(776), info.getInt(788)));
        }
        parameters = List.copyOf(result);
    }

    // processing

    /** makes the plug-in ready for {@link #process} */
    public void start(double sampleRate, int blockSize) {
        this.sampleRate = sampleRate;
        this.blockSize = blockSize;
        processing.lock();
        try {
            deactivate();
            arrangeStereo();
            activate();
        } finally {
            processing.unlock();
        }
    }

    /** asks for stereo at the main buses and leaves the others alone. the plug-in may refuse */
    private void arrangeStereo() {
        int ins = busCount(kAudio, kInput);
        int outs = busCount(kAudio, kOutput);
        Memory inputs = arrangements(kInput, ins);
        Memory outputs = arrangements(kOutput, outs);
        Com.call(processor, 3, inputs, ins, outputs, outs);
    }

    private Memory arrangements(int direction, int count) {
        Memory result = new Memory(Math.max(1, count) * 8L);
        result.clear();
        for (int i = 0; i < count; i++) {
            Com.call(processor, 4, direction, i, result.share(i * 8L));
        }
        if (count > 0) result.setLong(0, kStereo);
        return result;
    }

    private int busCount(int type, int direction) {
        return Com.call(component, 7, type, direction);
    }

    private int[] channelsOf(int direction) {
        int[] result = new int[busCount(kAudio, direction)];
        Memory info = new Memory(276);
        for (int i = 0; i < result.length; i++) {
            info.clear();
            if (Com.call(component, 8, kAudio, direction, i, info) == Com.kResultOk) result[i] = info.getInt(8);
        }
        return result;
    }

    private void activate() {
        Memory setup = new Memory(24);
        setup.clear(); // realtime, 32 bit
        setup.setInt(8, blockSize);
        setup.setDouble(16, sampleRate);
        if (Com.call(processor, 7, setup) != Com.kResultOk) {
            logger.log(Level.WARNING, pluginClass + " refuses " + sampleRate + " Hz, " + blockSize + " samples");
        }

        in.channels = channelsOf(kInput);
        out.channels = channelsOf(kOutput);
        in.allocate(blockSize);
        out.allocate(blockSize);
        for (int direction : new int[] {kInput, kOutput}) {
            for (int type : new int[] {kAudio, kEvent}) {
                for (int i = 0; i < busCount(type, direction); i++) {
                    // the side chains and the extra outputs are not used
                    Com.call(component, 10, type, direction, i, i == 0 || type == kEvent ? TRUE : FALSE);
                }
            }
        }

        processData.clear();
        processData.setInt(12, in.channels.length);
        processData.setInt(16, out.channels.length);
        processData.setPointer(24, in.buffers);
        processData.setPointer(32, out.buffers);
        processData.setPointer(40, inputChanges.pointer());
        processData.setPointer(48, outputChanges.pointer());
        processData.setPointer(56, inputEvents.pointer());
        processData.setPointer(64, outputEvents.pointer());
        processData.setPointer(72, context);
        process = Com.method(processor, 9);
        processArguments = new Object[] {processor, processData};

        if (Com.call(component, 11, TRUE) != Com.kResultOk) {
            throw new Vst3Exception("cannot activate " + pluginClass);
        }
        active = true;
        Com.call(processor, 6); // getLatencySamples, which is to be asked for now
        Com.call(processor, 8, TRUE); // setProcessing, which many do not implement
    }

    private void deactivate() {
        if (!active) return;
        active = false;
        Com.call(processor, 8, FALSE);
        Com.call(component, 11, FALSE);
    }

    /** the channels of the main input */
    public int getNumInputs() {
        return in.main();
    }

    /** the channels of the main output */
    public int getNumOutputs() {
        return out.main();
    }

    /**
     * Renders one block, for the audio thread.
     *
     * @param inputs one array per channel of the main input; those missing are silent
     * @param outputs one array per channel of the main output, filled in
     * @param frames at most the block size
     */
    public void process(float[][] inputs, float[][] outputs, int frames) {
        if (frames > blockSize) throw new IllegalArgumentException(frames + " > " + blockSize);
        // while it is being restarted there is silence, rather than an audio thread that waits
        if (!processing.tryLock()) {
            silence(outputs, frames);
            return;
        }
        try {
            if (!active) {
                silence(outputs, frames);
                return;
            }
            long bytes = blockSize * (long) Float.BYTES;
            in.samples.clear();
            for (int i = 0; i < Math.min(inputs.length, in.main()); i++) {
                in.samples.write(i * bytes, inputs[i], 0, frames);
            }
            out.samples.clear();
            // the plug-in writes these
            for (int i = 0; i < out.channels.length; i++) out.buffers.setLong(i * 24L + 8, 0);

            inputChanges.clear();
            outputChanges.clear();
            inputEvents.clear();
            outputEvents.clear();
            synchronized (edits) {
                edits.forEach((id, value) -> inputChanges.queue(id).add(0, value));
                edits.clear();
            }
            synchronized (midi) {
                for (Midi m : midi) inputEvents.addMidi(m.message, Math.clamp(m.offset, 0, frames - 1));
                midi.clear();
            }
            writeContext();
            processData.setInt(8, frames);

            process.invokeInt(processArguments);

            samplePosition += frames;
            for (int i = 0; i < Math.min(outputs.length, out.main()); i++) {
                out.samples.read(i * bytes, outputs[i], 0, frames);
            }
            if (outputChanges.count > 0) {
                synchronized (this.outputs) {
                    for (int i = 0; i < outputChanges.count; i++) {
                        ValueQueue queue = outputChanges.get(i);
                        if (queue.count > 0) this.outputs.put(queue.id, queue.last());
                    }
                }
            }
        } finally {
            processing.unlock();
        }
    }

    private static void silence(float[][] outputs, int frames) {
        for (float[] output : outputs) java.util.Arrays.fill(output, 0, frames, 0);
    }

    private void writeContext() {
        double quarters = samplePosition / sampleRate * host.getTempo() / 60;
        double bar = host.getTimeSigNumerator() * 4.0 / host.getTimeSigDenominator();
        // kContTimeValid, kTimeSigValid, kBarPositionValid, kTempoValid, kProjectTimeMusicValid
        int state = 1 << 17 | 1 << 13 | 1 << 11 | 1 << 10 | 1 << 9;
        if (host.isPlaying()) state |= 1 << 1;
        context.setInt(0, state);
        context.setDouble(8, sampleRate);
        context.setLong(16, samplePosition);
        context.setLong(32, samplePosition);
        context.setDouble(40, quarters);
        context.setDouble(48, Math.floor(quarters / bar) * bar);
        context.setDouble(72, host.getTempo());
        context.setInt(80, host.getTimeSigNumerator());
        context.setInt(84, host.getTimeSigDenominator());
    }

    /**
     * Queues a midi message for the next block.
     * <p>
     * VST 3 has events for notes, poly pressure and sysex only. Controllers, pitch bend and channel
     * pressure go to the parameters the plug-in assigned to them, and a program change to its
     * program parameter; without such a parameter they are dropped.
     *
     * @param offset how far into the block, in samples. for events only
     */
    public void sendMidi(byte[] message, int offset) {
        if (message.length == 0) return;
        int channel = message[0] & 0x0f;
        switch (message[0] & 0xf0) {
            case 0x80, 0x90, 0xa0 -> {
                if (message.length >= 3) queueEvent(message, offset);
            }
            case 0xb0 -> {
                if (message.length >= 3) control(channel, message[1], message[2] / 127.0);
            }
            case 0xc0 -> {
                if (message.length >= 2) setProgram(message[1]);
            }
            case 0xd0 -> {
                if (message.length >= 2) control(channel, kAfterTouch, message[1] / 127.0);
            }
            case 0xe0 -> {
                if (message.length >= 3) control(channel, kPitchBend, (message[1] | message[2] << 7) / 16383.0);
            }
            default -> {
                if ((message[0] & 0xff) == 0xf0) queueEvent(message, offset);
            }
        }
    }

    private void queueEvent(byte[] message, int offset) {
        synchronized (midi) {
            midi.add(new Midi(message.clone(), offset));
        }
    }

    private void control(int channel, int number, double value) {
        if (midiMapping == null) return;
        IntByReference id = new IntByReference();
        if (Com.call(midiMapping, 3, 0, (short) channel, (short) number, id) == Com.kResultOk) {
            setParameter(id.getValue(), value);
        }
    }

    // parameters

    public String getName() {
        return pluginClass.getName();
    }

    public PluginClass getPluginClass() {
        return pluginClass;
    }

    /** an instrument, which is played with midi */
    public boolean isInstrument() {
        return pluginClass.isInstrument();
    }

    /** all of them, those that are {@link Parameter#isHidden() not to be shown} too */
    public List<Parameter> getParameters() {
        return parameters;
    }

    /** from 0 to 1, whatever it means to the plug-in */
    public double getParameter(int id) {
        return controller == null ? 0 : Com.callDouble(controller, 14, id);
    }

    public void setParameter(int id, double value) {
        if (controller == null) return;
        Com.call(controller, 15, id, value);
        queueEdit(id, value);
    }

    /** a value as the plug-in spells it, without the unit */
    public String getDisplay(int id, double value) {
        if (controller == null) return "";
        Memory string = new Memory(Com.STRING128);
        string.clear();
        return Com.call(controller, 10, id, value, string) == Com.kResultOk ? Com.getString16(string, 0, 128) : "";
    }

    private void queueEdit(int id, double value) {
        synchronized (edits) {
            edits.remove(id); // to be the latest
            edits.put(id, value);
        }
    }

    /** from the editor. the controller knows already */
    void performEdit(int id, double value) {
        queueEdit(id, value);
        host.automate(this, id, value);
    }

    private Parameter programParameter() {
        for (Parameter p : parameters) {
            if (p.isProgramChange()) return p;
        }
        return null;
    }

    /** the names of the programs, empty for the many plug-ins that keep them to themselves */
    public List<String> getPrograms() {
        Parameter p = programParameter();
        List<String> result = new ArrayList<>();
        if (p != null && p.stepCount > 0) {
            for (int i = 0; i <= p.stepCount; i++) result.add(getDisplay(p.id, i / (double) p.stepCount));
        }
        return result;
    }

    public int getProgram() {
        Parameter p = programParameter();
        return p == null ? 0 : (int) Math.round(getParameter(p.id) * p.stepCount);
    }

    public void setProgram(int index) {
        Parameter p = programParameter();
        if (p == null || index < 0 || index > p.stepCount || p.stepCount == 0) return;
        setParameter(p.id, index / (double) p.stepCount);
    }

    /** the state of the plug-in as it keeps it itself, null when it does not */
    public byte[] getState() {
        Stream stream = new Stream(new byte[0]);
        try {
            return Com.call(component, 13, stream.pointer()) == Com.kResultOk ? stream.toByteArray() : null;
        } finally {
            stream.release();
        }
    }

    /** @param state from {@link #getState()} */
    public void setState(byte[] state) {
        Stream stream = new Stream(state);
        try {
            Com.call(component, 12, stream.pointer());
            if (controller != null) {
                stream.rewind();
                Com.call(controller, 5, stream.pointer()); // setComponentState
            }
        } finally {
            stream.release();
        }
    }

    // housekeeping

    /** a message that was sent on another thread than the main one */
    private record Late(Pointer target, Pointer message) {}

    private final Queue<Late> messages = new ConcurrentLinkedQueue<>();

    private static final Function isMainThread = NativeLibrary.getInstance("System").getFunction("pthread_main_np");

    /**
     * Passes a message from one half of the plug-in to the other. They may count on it to arrive
     * on the main thread, so it waits for {@link #idle()} when it is sent elsewhere.
     */
    int send(Pointer target, Pointer message) {
        if (isMainThread.invokeInt(new Object[0]) != 0) return Com.call(target, 5, message);
        Com.call(message, 1); // addRef
        messages.add(new Late(target, message));
        return Com.kResultOk;
    }

    /** from any thread, and often from inside a call to the plug-in */
    void requestRestart(int flags) {
        restart.getAndUpdate(f -> f | flags);
    }

    /** does what has piled up for the main thread. to be called some 25 times a second */
    public void idle() {
        if (closed || controller == null) return;

        Late late;
        while ((late = messages.poll()) != null) {
            Com.call(late.target, 5, late.message);
            Com.release(late.message);
        }

        Map<Integer, Double> changed;
        synchronized (outputs) {
            changed = new LinkedHashMap<>(outputs);
            outputs.clear();
        }
        changed.forEach((id, value) -> {
            Com.call(controller, 15, id, value);
            host.automate(this, id, value);
        });

        int flags = restart.getAndSet(0);
        if ((flags & (kReloadComponent | kIoChanged | kLatencyChanged)) != 0 && active) {
            processing.lock();
            try {
                deactivate();
                activate();
            } finally {
                processing.unlock();
            }
        }
        if ((flags & (kReloadComponent | kParamTitlesChanged | kMidiCCAssignmentChanged)) != 0) readParameters();
        if ((flags & (kReloadComponent | kParamValuesChanged | kParamTitlesChanged)) != 0) host.updateDisplay(this);
    }

    /** ends the plug-in. nothing else may be called afterwards, {@link #process} included */
    public void close() {
        if (closed) return;
        closed = true;
        processing.lock();
        try {
            closeEditor();
            if (component != null) deactivate();
            if (toComponent != null) {
                Com.call(componentPoint, 4, toController.pointer());
                Com.call(controllerPoint, 4, toComponent.pointer());
                Late late;
                while ((late = messages.poll()) != null) Com.release(late.message);
                toComponent.release();
                toController.release();
            }
            Com.release(componentPoint);
            Com.release(controllerPoint);
            Com.release(midiMapping);
            if (controller != null) {
                Com.call(controller, 16, (Pointer) null);
                if (separate) Com.call(controller, 4);
                Com.release(controller);
            }
            Com.release(processor);
            if (component != null) {
                Com.call(component, 4);
                Com.release(component);
            }
            if (handler != null) handler.release();
            inputChanges.release();
            outputChanges.release();
            inputEvents.release();
            outputEvents.release();
        } finally {
            processing.unlock();
        }
    }

    // the editor

    /** the size of an editor in points */
    public record Size(int width, int height) {}

    private static Size sizeAt(Pointer rect) {
        return new Size(rect.getInt(8) - rect.getInt(0), rect.getInt(12) - rect.getInt(4));
    }

    /**
     * Makes the editor, to be shown with {@link #attachEditor}.
     *
     * @return how big it wants to be, or null when there is no editor
     */
    public Size createEditor() {
        if (controller == null) return null;
        closeEditor();
        try (Signals ignored = new Signals()) {
            view = Com.callPointer(controller, 17, "editor");
        }
        if (view == null) return null;
        if (Com.call(view, 3, "NSView") != Com.kResultOk) {
            closeEditor();
            return null;
        }
        frame = new PlugFrame(this);
        Com.call(view, 12, frame.pointer()); // setFrame
        return getEditorSize();
    }

    /** null when there is no editor, or it does not say */
    public Size getEditorSize() {
        if (view == null) return null;
        Memory rect = new Memory(16);
        rect.clear();
        if (Com.call(view, 9, rect) != Com.kResultOk) return null;
        Size size = sizeAt(rect);
        return size.width > 0 && size.height > 0 ? size : null;
    }

    private boolean attached;

    /** @param nsView the {@code NSView*} to put it in */
    public boolean attachEditor(Pointer nsView) {
        if (view == null) return false;
        attached = Com.call(view, 4, nsView, "NSView") == Com.kResultOk;
        return attached;
    }

    /** to be called before the {@code NSView} is gone */
    public void closeEditor() {
        if (view == null) return;
        Pointer v = view;
        view = null;
        if (frame != null) Com.call(v, 12, (Pointer) null);
        if (attached) Com.call(v, 5); // removed
        attached = false;
        Com.release(v);
        if (frame != null) frame.release();
        frame = null;
    }

    boolean resizeView(Pointer view, Pointer rect) {
        Size size = sizeAt(rect);
        if (!host.sizeWindow(this, size.width, size.height)) return false;
        Com.call(view, 10, rect); // onSize
        return true;
    }

    @Override public String toString() {
        return "Vst3Plugin[" + pluginClass + "]";
    }
}
