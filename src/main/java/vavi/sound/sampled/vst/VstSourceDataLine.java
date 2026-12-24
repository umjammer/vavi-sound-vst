/*
 * Copyright (c) 2026 by Naohide Sano, All rights reserved.
 *
 * Programmed by Naohide Sano
 */

package vavi.sound.sampled.vst;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioFormat.Encoding;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.BooleanControl;
import javax.sound.sampled.Control;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.FloatControl;
import javax.sound.sampled.Line;
import javax.sound.sampled.LineEvent;
import javax.sound.sampled.LineListener;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.SourceDataLine;

import vavi.sound.vst.HostedPlugin;

import static java.lang.System.getLogger;


/**
 * A {@link SourceDataLine} that plays through a chain of VST effects.
 * <p>
 * The effects work on the thread that writes, and the result goes to a line of the jdk. That line
 * blocks when it is full, so the sound device, and nothing else, paces the writer.
 * <p>
 * graph: {@link #write} &rarr; effect&hellip; &rarr; gain &rarr; a {@link SourceDataLine} of the jdk
 * <p>
 * The effects always work in stereo; mono input is duplicated.
 * <p>
 * system property
 * <li> {@code vavi.sound.sampled.vst.VstSourceDataLine.effects} ... the effect chain, see
 *      {@link #setEffects(String)}, default none </li>
 * <li> {@code vavi.sound.sampled.vst.VstSourceDataLine.mixer} ... the name of the mixer to play
 *      with, default is the first one of the jdk that is able to </li>
 * <p>
 * usage with gervill:
 * <pre>
 *  System.setProperty("javax.sound.sampled.SourceDataLine", "#VST Mixer");
 *  System.setProperty("vavi.sound.sampled.vst.VstSourceDataLine.effects", "Surge XT Effects,Reverb?Amount=0.2");
 *  Synthesizer synthesizer = MidiSystem.getSynthesizer(); // "#Gervill"
 *  synthesizer.open();
 * </pre>
 * or, when you want to keep a handle on the chain:
 * <pre>
 *  VstSourceDataLine line = new VstSourceDataLine();
 *  line.setEffects("Reverb");
 *  line.open(new AudioFormat(44100, 16, 2, true, false));
 *  HostedPlugin reverb = line.getEffects().getFirst();
 *  Cocoa.runOnMainThread(() -> reverb.setParameter(1, 0.2f));
 *  new SoftSynthesizer().open(line, null);
 * </pre>
 *
 * @author <a href="mailto:umjammer@gmail.com">Naohide Sano</a> (nsano)
 * @version 0.00 2026-12-24 nsano initial version <br>
 */
public class VstSourceDataLine implements SourceDataLine {

    private static final Logger logger = getLogger(VstSourceDataLine.class.getName());

    private static final int CHANNELS = VstEffectChain.CHANNELS;

    /** the most the effects are given at once, in frames */
    private static final int BLOCK_SIZE = 512;

    /** of the line of the jdk: 16 bit stereo */
    private static final int OUTPUT_FRAME_SIZE = 2 * CHANNELS;

    /** */
    public static final DataLine.Info info = new DataLine.Info(SourceDataLine.class, formats(),
            AudioSystem.NOT_SPECIFIED, AudioSystem.NOT_SPECIFIED);

    private static AudioFormat[] formats() {
        List<AudioFormat> formats = new ArrayList<>();
        for (int channels = 1; channels <= CHANNELS; channels++) {
            for (boolean bigEndian : new boolean[] {false, true}) {
                for (int bits : new int[] {16, 24, 32}) {
                    formats.add(format(Encoding.PCM_SIGNED, bits, channels, bigEndian));
                }
                formats.add(format(Encoding.PCM_FLOAT, 32, channels, bigEndian));
            }
            formats.add(format(Encoding.PCM_SIGNED, 8, channels, false));
            formats.add(format(Encoding.PCM_UNSIGNED, 8, channels, false));
        }
        return formats.toArray(AudioFormat[]::new);
    }

    private static AudioFormat format(Encoding encoding, int bits, int channels, boolean bigEndian) {
        return new AudioFormat(encoding, AudioSystem.NOT_SPECIFIED, bits, channels, bits / 8 * channels,
                AudioSystem.NOT_SPECIFIED, bigEndian);
    }

    /** whether this can be the line described by {@code requested} */
    public static boolean supports(Line.Info requested) {
        if (!requested.getLineClass().isAssignableFrom(VstSourceDataLine.class)) {
            return false;
        }
        if (requested instanceof DataLine.Info dataLineInfo && dataLineInfo.getFormats().length > 0) {
            for (AudioFormat format : dataLineInfo.getFormats()) {
                if (info.isFormatSupported(format)) return true;
            }
            return false;
        }
        return true;
    }

    /** the effect chain, {@code null} means "ask the system property" */
    private String effects;

    private AudioFormat format = new AudioFormat(44100, 16, 2, true, false);

    private volatile VstEffectChain chain;

    /** where the result goes. it is kept after close for its position */
    private volatile SourceDataLine output;

    private volatile boolean open;

    private volatile boolean started;

    /** held while the effects are working, so that they are not closed meanwhile */
    private final Object processing = new Object();

    private final float[][] samples = new float[CHANNELS][BLOCK_SIZE];

    private final byte[] result = new byte[BLOCK_SIZE * OUTPUT_FRAME_SIZE];

    private final List<LineListener> listeners = new CopyOnWriteArrayList<>();

//#region controls

    /** after the effects, so that they work on the original */
    private static final class Gain extends FloatControl {

        /** -80 dB */
        private static final float MINIMUM = -80;

        Gain() {
            super(Type.MASTER_GAIN, MINIMUM, 6.0206f, 0.1f, -1, 0, "dB", "Minimum", "", "Maximum");
        }

        float linear() {
            return getValue() <= MINIMUM ? 0 : (float) Math.pow(10, getValue() / 20);
        }
    }

    private static final class Mute extends BooleanControl {

        Mute() {
            super(Type.MUTE, false);
        }
    }

    private final Gain gain = new Gain();

    private final Mute mute = new Mute();

    @Override
    public Control[] getControls() {
        return new Control[] {gain, mute};
    }

    @Override
    public boolean isControlSupported(Control.Type control) {
        return control.equals(gain.getType()) || control.equals(mute.getType());
    }

    @Override
    public Control getControl(Control.Type control) {
        for (Control c : getControls()) {
            if (c.getType().equals(control)) return c;
        }
        throw new IllegalArgumentException("control not supported: " + control);
    }

//#endregion

    /**
     * Sets the effect chain, overriding the system property. It takes effect on the next open.
     * <p>
     * It is a comma separated list of {@code plugin[#name][?parameter=value;parameter=value...]}:
     * <li> plugin ... the file name of an installed one, with or without the extension
     *      (VST 3 goes first without), or a path </li>
     * <li> name ... which plug-in of a VST 3 module that has many, default is the first </li>
     * <li> parameter ... its name, ignoring case, or its index </li>
     * <li> value ... from 0 to 1, that is how VST has them all </li>
     * ex. {@code "Surge XT Effects,Reverb.vst3?Amount=0.2;0=0.5"}
     *
     * @param effects null or empty for no effects
     * @throws IllegalArgumentException when it is not written like that. whether the plug-ins and
     *         the parameters exist turns out on open
     */
    public void setEffects(String effects) {
        if (open) throw new IllegalStateException("close the line before changing the effects");
        String value = effects == null ? "" : effects;
        VstEffectChain.Spec.parse(value);
        this.effects = value;
    }

    /**
     * The effects, in order, empty unless the line is open. They are to be used on the main thread,
     * see {@link vavi.sound.vst.Cocoa#runOnMainThread}, and not to be closed.
     */
    public List<HostedPlugin> getEffects() {
        VstEffectChain chain = this.chain;
        return open && chain != null ? chain.getPlugins() : List.of();
    }

    /**
     * A line to play the result with. It must not be asked of {@link AudioSystem} in general,
     * because the system property that makes players use this line would give us another of these.
     */
    private static SourceDataLine findOutput(DataLine.Info info) throws LineUnavailableException {
        String name = System.getProperty(VstSourceDataLine.class.getName() + ".mixer", "");
        for (Mixer.Info mixerInfo : AudioSystem.getMixerInfo()) {
            if (mixerInfo == VstMixer.mixerInfo) continue;
            if (!name.isEmpty() && !mixerInfo.getName().equals(name)) continue;
            Mixer mixer = AudioSystem.getMixer(mixerInfo);
            if (name.isEmpty() && !mixer.getClass().getName().startsWith("com.sun.media.sound.")) continue;
            if (mixer.isLineSupported(info)) return (SourceDataLine) mixer.getLine(info);
        }
        throw new LineUnavailableException("no mixer " + (name.isEmpty() ? "" : name + " ") + "to play " + info);
    }

    @Override
    public void open(AudioFormat format, int bufferSize) throws LineUnavailableException {
        if (open) throw new IllegalStateException("already open");
        if (!info.isFormatSupported(format)) throw new IllegalArgumentException("unsupported format: " + format);

        float sampleRate = format.getSampleRate() == AudioSystem.NOT_SPECIFIED ? 44100 : format.getSampleRate();
        AudioFormat outputFormat = new AudioFormat(sampleRate, 16, CHANNELS, true, false);
        SourceDataLine line = findOutput(new DataLine.Info(SourceDataLine.class, outputFormat));

        String spec = effects != null ? effects : System.getProperty(VstSourceDataLine.class.getName() + ".effects", "");
        VstEffectChain newChain;
        try {
            newChain = new VstEffectChain(VstEffectChain.Spec.parse(spec), Math.round(sampleRate), BLOCK_SIZE);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            LineUnavailableException unavailable = new LineUnavailableException("cannot load the effects: " + e.getMessage());
            unavailable.initCause(e);
            throw unavailable;
        }
        try {
            if (bufferSize > 0) {
                line.open(outputFormat, Math.max(1, bufferSize / format.getFrameSize()) * OUTPUT_FRAME_SIZE);
            } else {
                line.open(outputFormat);
            }
        } catch (LineUnavailableException | RuntimeException e) {
            newChain.close();
            throw e;
        }

        this.format = format;
        chain = newChain;
        output = line;
        started = false;
        open = true;
        logger.log(Level.DEBUG, "open: " + format + ", effects: " + newChain.getPlugins().size());
        fireUpdate(LineEvent.Type.OPEN);
    }

    @Override
    public void open(AudioFormat format) throws LineUnavailableException {
        open(format, 0);
    }

    @Override
    public void open() throws LineUnavailableException {
        open(format, 0);
    }

    /** what {@link #open()} is going to use */
    void setFormat(AudioFormat format) {
        this.format = format;
    }

    @Override
    public void start() {
        if (!open || started) return;
        started = true;
        output.start();
        fireUpdate(LineEvent.Type.START);
    }

    @Override
    public void stop() {
        if (!open || !started) return;
        started = false;
        output.stop();
        fireUpdate(LineEvent.Type.STOP);
    }

    @Override
    public int write(byte[] b, int off, int len) {
        int frameSize = format.getFrameSize();
        if (len % frameSize != 0) {
            throw new IllegalArgumentException("not a whole number of frames: " + len + " bytes of " + frameSize);
        }
        if (off < 0 || len > b.length - off) throw new ArrayIndexOutOfBoundsException(off + " + " + len);
        int written = 0;
        while (written < len) {
            int frames = Math.min(BLOCK_SIZE, (len - written) / frameSize);
            synchronized (processing) {
                if (!open) break;
                decode(b, off + written, frames);
                chain.process(samples, frames);
                encode(frames);
            }
            int accepted = output.write(result, 0, frames * OUTPUT_FRAME_SIZE) / OUTPUT_FRAME_SIZE;
            written += accepted * frameSize;
            if (accepted < frames) break; // stopped, flushed or closed meanwhile
        }
        return written;
    }

    /** interleaved pcm of any format to {@link #samples} */
    private void decode(byte[] b, int off, int frames) {
        int channels = format.getChannels();
        int bytes = format.getSampleSizeInBits() / 8;
        boolean bigEndian = format.isBigEndian();
        boolean isFloat = format.getEncoding().equals(Encoding.PCM_FLOAT);
        boolean isUnsigned = format.getEncoding().equals(Encoding.PCM_UNSIGNED);
        int p = off;
        for (int f = 0; f < frames; f++) {
            for (int c = 0; c < channels; c++, p += bytes) {
                int x = 0; // aligned to the top
                for (int i = 0; i < bytes; i++) {
                    x |= (b[p + i] & 0xff) << 8 * (bigEndian ? 3 - i : 4 - bytes + i);
                }
                if (isUnsigned) x ^= 0x8000_0000;
                samples[c][f] = isFloat ? Float.intBitsToFloat(x) : x / 0x1p31f;
            }
            if (channels == 1) samples[1][f] = samples[0][f];
        }
    }

    /** {@link #samples} to {@link #result} */
    private void encode(int frames) {
        float volume = mute.getValue() ? 0 : gain.linear();
        int p = 0;
        for (int f = 0; f < frames; f++) {
            for (int c = 0; c < CHANNELS; c++) {
                int x = Math.clamp(Math.round(samples[c][f] * volume * 0x1p15f), Short.MIN_VALUE, Short.MAX_VALUE);
                result[p++] = (byte) x;
                result[p++] = (byte) (x >> 8);
            }
        }
    }

    /** what the effects still have to say, like the tail of a reverb, is not waited for */
    @Override
    public void drain() {
        if (open) output.drain();
    }

    @Override
    public void flush() {
        if (open) output.flush();
    }

    @Override
    public void close() {
        VstEffectChain closing;
        synchronized (processing) {
            if (!open) return;
            open = false;
            started = false;
            closing = chain;
            chain = null;
        }
        output.close(); // lets a blocked writer go
        closing.close();
        fireUpdate(LineEvent.Type.CLOSE);
    }

    @Override
    public boolean isOpen() {
        return open;
    }

    @Override
    public boolean isRunning() {
        return open && output.isRunning();
    }

    @Override
    public boolean isActive() {
        return open && output.isActive();
    }

    @Override
    public AudioFormat getFormat() {
        return format;
    }

    /** from bytes of the output to bytes of what is written here */
    private int toInput(int bytes) {
        return bytes / OUTPUT_FRAME_SIZE * format.getFrameSize();
    }

    @Override
    public int getBufferSize() {
        return open ? toInput(output.getBufferSize()) : 0;
    }

    @Override
    public int available() {
        return open ? toInput(output.available()) : 0;
    }

    @Override
    public int getFramePosition() {
        return (int) getLongFramePosition();
    }

    @Override
    public long getLongFramePosition() {
        SourceDataLine line = output;
        return line == null ? 0 : line.getLongFramePosition();
    }

    @Override
    public long getMicrosecondPosition() {
        SourceDataLine line = output;
        return line == null ? 0 : line.getMicrosecondPosition();
    }

    @Override
    public float getLevel() {
        return AudioSystem.NOT_SPECIFIED;
    }

    @Override
    public Line.Info getLineInfo() {
        return info;
    }

    @Override
    public void addLineListener(LineListener listener) {
        listeners.add(listener);
    }

    @Override
    public void removeLineListener(LineListener listener) {
        listeners.remove(listener);
    }

    private void fireUpdate(LineEvent.Type type) {
        LineEvent event = new LineEvent(this, type, getLongFramePosition());
        listeners.forEach(l -> l.update(event));
    }
}
