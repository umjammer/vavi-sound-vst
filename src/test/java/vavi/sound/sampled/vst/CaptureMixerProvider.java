/*
 * Copyright (c) 2026 by Naohide Sano, All rights reserved.
 *
 * Programmed by Naohide Sano
 */

package vavi.sound.sampled.vst;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Proxy;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.SourceDataLine;
import javax.sound.sampled.spi.MixerProvider;


/**
 * A mixer whose line keeps what is written to it, to test without a sound card.
 *
 * @author <a href="mailto:umjammer@gmail.com">Naohide Sano</a> (nsano)
 * @version 0.00 2026-12-24 nsano initial version <br>
 */
public class CaptureMixerProvider extends MixerProvider {

    static final String NAME = "Capture Mixer";

    private static final Mixer.Info info = new Mixer.Info(NAME, "vavi", "for tests", "0") {};

    /** what the last line that was opened got */
    static ByteArrayOutputStream captured;
    static AudioFormat format;

    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }

    @Override public Mixer.Info[] getMixerInfo() {
        return new Mixer.Info[] {info};
    }

    @Override public Mixer getMixer(Mixer.Info info) {
        if (info != CaptureMixerProvider.info) throw new IllegalArgumentException();
        return proxy(Mixer.class, (p, method, args) -> switch (method.getName()) {
            case "isLineSupported" -> args != null && ((javax.sound.sampled.Line.Info) args[0]).getLineClass() == SourceDataLine.class
                    && System.getProperty(VstSourceDataLine.class.getName() + ".mixer") != null;
            case "getLine" -> line();
            case "getMixerInfo" -> info;
            default -> throw new UnsupportedOperationException(method.getName());
        });
    }

    private static SourceDataLine line() {
        return proxy(SourceDataLine.class, (p, method, args) -> switch (method.getName()) {
            case "open" -> {
                captured = new ByteArrayOutputStream();
                format = (AudioFormat) args[0];
                yield null;
            }
            case "write" -> {
                captured.write((byte[]) args[0], (int) args[1], (int) args[2]);
                yield args[2];
            }
            case "getLongFramePosition" -> captured.size() / 4L;
            case "getBufferSize", "available" -> 4096;
            case "start", "stop", "drain", "flush", "close" -> null;
            default -> throw new UnsupportedOperationException(method.getName());
        });
    }
}
