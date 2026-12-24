/*
 * Copyright (c) 2026 by Naohide Sano, All rights reserved.
 *
 * Programmed by Naohide Sano
 */

package vavi.sound.sampled.vst;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.Control;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.Line;
import javax.sound.sampled.LineEvent;
import javax.sound.sampled.LineListener;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.Mixer;


/**
 * The mixer that has {@link VstSourceDataLine}s, any number of them.
 *
 * @author <a href="mailto:umjammer@gmail.com">Naohide Sano</a> (nsano)
 * @version 0.00 2026-12-24 nsano initial version <br>
 */
public class VstMixer implements Mixer {

    public static final Mixer.Info mixerInfo = new Mixer.Info(
            "VST Mixer",
            "vavi",
            "Mixer for VST effects",
            VstMixerProvider.version) {
    };

    private static final Line.Info info = new Line.Info(Mixer.class);

    /** the open ones */
    private final List<Line> lines = new CopyOnWriteArrayList<>();

    private final List<LineListener> listeners = new CopyOnWriteArrayList<>();

    private volatile boolean open;

    @Override
    public Mixer.Info getMixerInfo() {
        return mixerInfo;
    }

    @Override
    public Line.Info getLineInfo() {
        return info;
    }

    @Override
    public Line.Info[] getSourceLineInfo() {
        return new Line.Info[] {VstSourceDataLine.info};
    }

    @Override
    public Line.Info[] getSourceLineInfo(Line.Info info) {
        return isLineSupported(info) ? getSourceLineInfo() : new Line.Info[0];
    }

    @Override
    public Line.Info[] getTargetLineInfo() {
        return new Line.Info[0];
    }

    @Override
    public Line.Info[] getTargetLineInfo(Line.Info info) {
        return new Line.Info[0];
    }

    @Override
    public boolean isLineSupported(Line.Info info) {
        return VstSourceDataLine.supports(info);
    }

    /** @return a new line. it is to be opened */
    @Override
    public Line getLine(Line.Info info) throws LineUnavailableException {
        if (!isLineSupported(info)) {
            throw new IllegalArgumentException("line is not supported: " + info);
        }
        VstSourceDataLine line = new VstSourceDataLine();
        if (info instanceof DataLine.Info dataLineInfo) {
            for (AudioFormat format : dataLineInfo.getFormats()) {
                if (VstSourceDataLine.info.isFormatSupported(format)) {
                    line.setFormat(format);
                    break;
                }
            }
        }
        line.addLineListener(event -> {
            if (event.getType() == LineEvent.Type.OPEN) {
                lines.add(line);
            } else if (event.getType() == LineEvent.Type.CLOSE) {
                lines.remove(line);
            }
        });
        return line;
    }

    /**
     * There is no limit actually, but {@link AudioSystem} takes a mixer with more than one line
     * for the default one, before those of the jdk. This is to be used only when asked for.
     */
    @Override
    public int getMaxLines(Line.Info info) {
        return isLineSupported(info) ? 1 : 0;
    }

    @Override
    public Line[] getSourceLines() {
        return lines.toArray(Line[]::new);
    }

    @Override
    public Line[] getTargetLines() {
        return new Line[0];
    }

    @Override
    public void open() {
        if (open) return;
        open = true;
        fireUpdate(LineEvent.Type.OPEN);
    }

    /** closes the lines too */
    @Override
    public void close() {
        lines.forEach(Line::close);
        if (!open) return;
        open = false;
        fireUpdate(LineEvent.Type.CLOSE);
    }

    @Override
    public boolean isOpen() {
        return open;
    }

    private void fireUpdate(LineEvent.Type type) {
        LineEvent event = new LineEvent(this, type, AudioSystem.NOT_SPECIFIED);
        listeners.forEach(l -> l.update(event));
    }

    @Override
    public Control[] getControls() {
        return new Control[0];
    }

    @Override
    public boolean isControlSupported(Control.Type control) {
        return false;
    }

    @Override
    public Control getControl(Control.Type control) {
        throw new IllegalArgumentException("control not supported: " + control);
    }

    @Override
    public void addLineListener(LineListener listener) {
        listeners.add(listener);
    }

    @Override
    public void removeLineListener(LineListener listener) {
        listeners.remove(listener);
    }

    @Override
    public void synchronize(Line[] lines, boolean maintainSync) {
        throw new IllegalArgumentException("synchronization is not supported");
    }

    @Override
    public void unsynchronize(Line[] lines) {
        throw new IllegalArgumentException("synchronization is not supported");
    }

    @Override
    public boolean isSynchronizationSupported(Line[] lines, boolean maintainSync) {
        return false;
    }
}
