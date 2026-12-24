/*
 * Copyright (c) 2026 by Naohide Sano, All rights reserved.
 *
 * Programmed by Naohide Sano
 */

package vavi.sound.sampled.vst;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioFormat.Encoding;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.BooleanControl;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.FloatControl;
import javax.sound.sampled.LineEvent;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.SourceDataLine;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import vavi.util.properties.annotation.Property;
import vavi.util.properties.annotation.PropsEntity;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;


/**
 * VstSourceDataLineTest.
 * <p>
 * Effects are tried only when {@code local.properties} has {@code vst.effects}, a chain as
 * {@link VstSourceDataLine#setEffects(String)} takes it.
 *
 * @author <a href="mailto:umjammer@gmail.com">Naohide Sano</a> (nsano)
 * @version 0.00 2026-12-24 nsano initial version <br>
 */
@PropsEntity(url = "file:local.properties")
class VstSourceDataLineTest {

    static boolean localPropertiesExists() {
        return Files.exists(Paths.get("local.properties"));
    }

    static final String MIXER = VstSourceDataLine.class.getName() + ".mixer";

    @Property(name = "vst.effects")
    String effects = "";

    final VstSourceDataLine line = new VstSourceDataLine();

    @BeforeEach
    void setup() throws Exception {
        if (localPropertiesExists()) PropsEntity.Util.bind(this);
        System.setProperty(MIXER, CaptureMixerProvider.NAME);
    }

    @AfterEach
    void teardown() {
        line.close();
        System.clearProperty(MIXER);
    }

    static short[] captured() {
        ShortBuffer b = ByteBuffer.wrap(CaptureMixerProvider.captured.toByteArray())
                .order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
        short[] result = new short[b.remaining()];
        b.get(result);
        return result;
    }

    short[] play(AudioFormat format, byte[] pcm) throws Exception {
        line.open(format);
        line.start();
        assertEquals(pcm.length, line.write(pcm, 0, pcm.length));
        line.drain();
        line.close();
        return captured();
    }

    @Test
    @DisplayName("every format comes out as 16 bit stereo")
    void testFormats() throws Exception {
        short[] expected = {0x1234, 0x1234, -0x1234, -0x1234};
        for (boolean big : new boolean[] {false, true}) {
            ByteOrder order = big ? ByteOrder.BIG_ENDIAN : ByteOrder.LITTLE_ENDIAN;
            byte[] s16 = ByteBuffer.allocate(4).order(order).putShort((short) 0x1234).putShort((short) -0x1234).array();
            assertArrayEquals(expected, play(new AudioFormat(48000, 16, 1, true, big), s16));
            assertEquals(48000, CaptureMixerProvider.format.getSampleRate());

            byte[] s32 = ByteBuffer.allocate(8).order(order).putInt(0x12340000).putInt(-0x12340000).array();
            assertArrayEquals(expected, play(new AudioFormat(44100, 32, 1, true, big), s32));

            byte[] f32 = ByteBuffer.allocate(8).order(order).putFloat(0x1234 / 32768f).putFloat(-0x1234 / 32768f).array();
            assertArrayEquals(expected, play(new AudioFormat(Encoding.PCM_FLOAT, 44100, 32, 1, 4, 44100, big), f32));

            // -0x1234 is 0xedcc
            byte[] s24 = big ? new byte[] {0x12, 0x34, 0, (byte) 0xed, (byte) 0xcc, 0}
                    : new byte[] {0, 0x34, 0x12, 0, (byte) 0xcc, (byte) 0xed};
            assertArrayEquals(expected, play(new AudioFormat(44100, 24, 1, true, big), s24));
        }
        assertArrayEquals(new short[] {-32768, 0, 0x4000, 0x7f00},
                play(new AudioFormat(44100, 8, 2, false, false), new byte[] {0, (byte) 0x80, (byte) 0xc0, (byte) 0xff}));
    }

    @Test
    @DisplayName("longer than a block, clipping, gain and mute")
    void testWrite() throws Exception {
        AudioFormat format = new AudioFormat(44100, 16, 2, true, false);
        ByteBuffer b = ByteBuffer.allocate(4 * 1500).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 3000; i++) b.putShort((short) (i * 10));
        short[] original = play(format, b.array());
        assertEquals(3000, original.length);
        for (int i = 0; i < 3000; i++) assertEquals(i * 10, original[i]);

        FloatControl gain = (FloatControl) line.getControl(FloatControl.Type.MASTER_GAIN);
        gain.setValue(6.0206f);
        short[] louder = play(format, b.array());
        assertEquals(2000, louder[100], 1);
        assertEquals(Short.MAX_VALUE, louder[2999], "clipped, not wrapped");

        ((BooleanControl) line.getControl(BooleanControl.Type.MUTE)).setValue(true);
        assertEquals(0, play(format, b.array())[100]);
    }

    @Test
    void testLifecycle() throws Exception {
        List<LineEvent.Type> events = new ArrayList<>();
        line.addLineListener(e -> events.add(e.getType()));
        assertEquals(0, line.getLongFramePosition());
        AudioFormat format = new AudioFormat(44100, 16, 1, true, false);
        line.open(format, 2048);
        assertThrows(IllegalStateException.class, () -> line.open(format));
        assertThrows(IllegalStateException.class, () -> line.setEffects(""));
        assertThrows(IllegalArgumentException.class, () -> line.write(new byte[3], 0, 3));
        assertEquals(2048, line.getBufferSize(), "in bytes of mono");
        line.start();
        line.start();
        line.stop();
        line.close();
        line.close();
        assertEquals(List.of(LineEvent.Type.OPEN, LineEvent.Type.START, LineEvent.Type.STOP, LineEvent.Type.CLOSE), events);
        assertEquals(0, line.write(new byte[4], 0, 4));
        assertThrows(IllegalArgumentException.class, () -> line.open(new AudioFormat(44100, 16, 6, true, false)));
    }

    @Test
    void testMixer() throws Exception {
        AudioFormat format = new AudioFormat(22050, 16, 2, true, false);
        DataLine.Info info = new DataLine.Info(SourceDataLine.class, format);
        Mixer mixer = AudioSystem.getMixer(VstMixer.mixerInfo);
        assertTrue(mixer.isLineSupported(info));
        assertFalse(mixer.isLineSupported(new DataLine.Info(SourceDataLine.class, new AudioFormat(44100, 16, 6, true, false))));
        try (SourceDataLine line = (SourceDataLine) mixer.getLine(info)) {
            assertInstanceOf(VstSourceDataLine.class, line);
            line.open();
            assertEquals(22050, line.getFormat().getSampleRate());
            assertArrayEquals(new Object[] {line}, mixer.getSourceLines());
            mixer.close();
            assertFalse(line.isOpen());
            assertEquals(0, mixer.getSourceLines().length);
        }

        // what an unmodified player does
        System.setProperty("javax.sound.sampled.SourceDataLine", "#" + VstMixer.mixerInfo.getName());
        try {
            assertInstanceOf(VstSourceDataLine.class, AudioSystem.getSourceDataLine(format));
        } finally {
            System.clearProperty("javax.sound.sampled.SourceDataLine");
        }
    }

    @Test
    @DisplayName("being installed does not make it the default output")
    void testNotDefault() throws Exception {
        DataLine.Info info = new DataLine.Info(SourceDataLine.class, new AudioFormat(44100, 16, 2, true, false));
        System.clearProperty(MIXER);
        boolean device = false; // there may be no sound card
        for (Mixer.Info mixerInfo : AudioSystem.getMixerInfo()) {
            Mixer mixer = AudioSystem.getMixer(mixerInfo);
            device |= mixer.getClass().getName().startsWith("com.sun.media.sound.") && mixer.isLineSupported(info);
        }
        assumeTrue(device);
        assertFalse(AudioSystem.getLine(info) instanceof VstSourceDataLine);
    }

    @Test
    void testSpec() {
        assertEquals(List.of(
                new VstEffectChain.Spec("Surge XT Effects", null, Map.of()),
                new VstEffectChain.Spec("/a b/c.vst3", "mda Delay", Map.of("Dry/Wet Mix", 0.2f, "3", 1f))),
                VstEffectChain.Spec.parse(" Surge XT Effects, /a b/c.vst3#mda Delay ? Dry/Wet Mix = 0.2; 3=1; ,"));
        for (String wrong : List.of("a?b", "a?b=x", "a?b=20", "?b=1", "#c")) {
            assertThrows(IllegalArgumentException.class, () -> line.setEffects(wrong), wrong);
        }
        line.setEffects("no such plug-in at all");
        assertThrows(IllegalArgumentException.class, () -> line.open(new AudioFormat(44100, 16, 2, true, false)));
        assertFalse(line.isOpen());
    }

    @Test
    @EnabledOnOs(OS.MAC)
    @EnabledIf("localPropertiesExists")
    void testEffects() throws Exception {
        assumeFalse(effects.isEmpty());
        AudioFormat format = new AudioFormat(44100, 16, 2, true, false);
        ByteBuffer b = ByteBuffer.allocate(4 * 44100).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 44100; i++) {
            short v = (short) (Math.sin(2 * Math.PI * 440 * i / 44100) * 8000);
            b.putShort(v).putShort(v);
        }
        short[] dry = play(format, b.array());

        line.setEffects(effects);
        line.open(format);
        assertFalse(line.getEffects().isEmpty());
        line.close();
        assertTrue(line.getEffects().isEmpty());
        short[] wet = play(format, b.array());

        assertEquals(dry.length, wet.length);
        int peak = 0;
        for (short v : wet) peak = Math.max(peak, Math.abs(v));
        assertNotEquals(0, peak);
        assertFalse(java.util.Arrays.equals(dry, wet), "the effects do something");
    }
}
