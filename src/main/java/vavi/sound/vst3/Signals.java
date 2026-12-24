/*
 * Copyright (c) 2026 by Naohide Sano, All rights reserved.
 *
 * Programmed by Naohide Sano
 */

package vavi.sound.vst3;

import com.sun.jna.Function;
import com.sun.jna.Memory;
import com.sun.jna.NativeLibrary;


/**
 * Keeps the signal handlers of the jvm.
 * <p>
 * The jvm lives on signals like SIGSEGV, for null checks and safepoints among others. There are
 * plug-ins that install a crash handler of their own, which then takes the next one of those for
 * a crash and kills the process. So the handlers are put back after a plug-in had a chance to.
 *
 * @author <a href="mailto:umjammer@gmail.com">Naohide Sano</a> (nsano)
 * @version 0.00 2026-12-24 nsano initial version <br>
 */
final class Signals implements AutoCloseable {

    /** SIGILL, SIGTRAP, SIGFPE, SIGBUS, SIGSEGV of macOS */
    private static final int[] SIGNALS = {4, 5, 8, 10, 11};

    /** {@code sizeof(struct sigaction)}: a pointer, the mask and the flags */
    private static final int SIZE = 16;

    private static final Function sigaction = NativeLibrary.getInstance("System").getFunction("sigaction");

    private final Memory saved = new Memory(SIGNALS.length * (long) SIZE);

    /** remembers the handlers as they are, to be restored on close */
    Signals() {
        for (int i = 0; i < SIGNALS.length; i++) {
            sigaction.invokeInt(new Object[] {SIGNALS[i], null, saved.share(i * (long) SIZE)});
        }
    }

    @Override public void close() {
        for (int i = 0; i < SIGNALS.length; i++) {
            sigaction.invokeInt(new Object[] {SIGNALS[i], saved.share(i * (long) SIZE), null});
        }
    }
}
