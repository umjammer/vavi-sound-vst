/*
 * Copyright (c) 2026 by Naohide Sano, All rights reserved.
 *
 * Programmed by Naohide Sano
 */

package vavi.sound.sampled.vst;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.Mixer.Info;
import javax.sound.sampled.spi.MixerProvider;


/**
 * VstMixerProvider.
 *
 * @author <a href="mailto:umjammer@gmail.com">Naohide Sano</a> (nsano)
 * @version 0.00 2026-12-24 nsano initial version <br>
 */
public class VstMixerProvider extends MixerProvider {

    static final String version = version();

    private static String version() {
        try (InputStream is = VstMixerProvider.class.getResourceAsStream("/META-INF/maven/vavi/vavi-sound-vst/pom.properties")) {
            if (is == null) return System.getProperty("vavi.test.version", "undefined");
            Properties props = new Properties();
            props.load(is);
            return props.getProperty("version", "undefined in pom.properties");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public Info[] getMixerInfo() {
        return new Info[] {VstMixer.mixerInfo};
    }

    @Override
    public Mixer getMixer(Info info) {
        if (info != VstMixer.mixerInfo) {
            throw new IllegalArgumentException("info is not suitable for this provider");
        }
        return new VstMixer();
    }
}
