/*
 * Copyright (c) 2026 by Naohide Sano, All rights reserved.
 *
 * Programmed by Naohide Sano
 */

package vavi.sound.vst3;


/**
 * A VST 3 module or plug-in cannot be used.
 *
 * @author <a href="mailto:umjammer@gmail.com">Naohide Sano</a> (nsano)
 * @version 0.00 2026-12-24 nsano initial version <br>
 */
public class Vst3Exception extends RuntimeException {

    public Vst3Exception(String message) {
        super(message);
    }
}
