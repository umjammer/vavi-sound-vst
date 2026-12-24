/*
 * Copyright (c) 2026 by Naohide Sano, All rights reserved.
 *
 * Programmed by Naohide Sano
 */

package vavi.sound.vst3;


/**
 * What a {@link Vst3Plugin} asks of the application and tells it. Every method has an answer that
 * is safe to leave alone.
 *
 * @author <a href="mailto:umjammer@gmail.com">Naohide Sano</a> (nsano)
 * @version 0.00 2026-12-24 nsano initial version <br>
 */
public interface Vst3Host {

    default double getTempo() {
        return 120;
    }

    default int getTimeSigNumerator() {
        return 4;
    }

    default int getTimeSigDenominator() {
        return 4;
    }

    /** whether the transport is rolling */
    default boolean isPlaying() {
        return true;
    }

    /**
     * A parameter was changed by the plug-in: in its editor, or by its processing.
     *
     * @param id a {@link Vst3Plugin.Parameter#id()}
     */
    default void automate(Vst3Plugin plugin, int id, double value) {
    }

    /** values or names of many parameters have changed, so they are to be read again */
    default void updateDisplay(Vst3Plugin plugin) {
    }

    /** the editor asks to be resized; answering true means the window was, or is going to be */
    default boolean sizeWindow(Vst3Plugin plugin, int width, int height) {
        return false;
    }
}
