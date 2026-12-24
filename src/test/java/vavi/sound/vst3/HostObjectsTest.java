/*
 * Copyright (c) 2026 by Naohide Sano, All rights reserved.
 *
 * Programmed by Naohide Sano
 */

package vavi.sound.vst3;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

import com.sun.jna.Memory;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.LongByReference;
import com.sun.jna.ptr.PointerByReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import vavi.util.properties.annotation.Property;
import vavi.util.properties.annotation.PropsEntity;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;


/**
 * HostObjectsTest.
 * <p>
 * The objects are called through their native function tables, as a plug-in does. A plug-in is
 * tried only when {@code local.properties} names one as {@code vst3.plugin}.
 *
 * @author <a href="mailto:umjammer@gmail.com">Naohide Sano</a> (nsano)
 * @version 0.00 2026-12-24 nsano initial version <br>
 */
@PropsEntity(url = "file:local.properties")
class HostObjectsTest {

    static boolean localPropertiesExists() {
        return Files.exists(Paths.get("local.properties"));
    }

    @Property(name = "vst3.plugin")
    String vst3 = "";

    @BeforeEach
    void setup() throws Exception {
        if (localPropertiesExists()) PropsEntity.Util.bind(this);
    }

    @Test
    void testReferences() {
        HostObjects.Stream stream = new HostObjects.Stream(new byte[0]);
        Pointer p = stream.pointer();
        assertEquals(p, Com.query(p, Com.FUnknown));
        assertEquals(p, Com.query(p, Com.IBStream));
        assertNull(Com.query(p, Com.IMessage));
        assertEquals(2, Com.call(p, 2));
        assertEquals(1, Com.call(p, 2));
        assertEquals(0, stream.release());
    }

    @Test
    void testStream() {
        HostObjects.Stream stream = new HostObjects.Stream(new byte[0]);
        Pointer p = stream.pointer();
        byte[] data = "0123456789".getBytes(StandardCharsets.US_ASCII);
        IntByReference count = new IntByReference();
        for (int i = 0; i < 10; i++) {
            assertEquals(Com.kResultOk, Com.call(p, 4, data, data.length, count));
            assertEquals(10, count.getValue());
        }
        assertEquals(100, stream.toByteArray().length);

        LongByReference position = new LongByReference();
        assertEquals(Com.kResultOk, Com.call(p, 5, -5L, 2, position)); // from the end
        assertEquals(95, position.getValue());
        Memory buffer = new Memory(10);
        assertEquals(Com.kResultOk, Com.call(p, 3, buffer, 10, count));
        assertEquals(5, count.getValue(), "no more than there is");
        assertArrayEquals("56789".getBytes(StandardCharsets.US_ASCII), buffer.getByteArray(0, 5));
        assertEquals(Com.kResultOk, Com.call(p, 6, position));
        assertEquals(100, position.getValue());
        assertEquals(Com.kInvalidArgument, Com.call(p, 5, -1L, 0, null));
        // the count is optional
        assertEquals(Com.kResultOk, Com.call(p, 4, data, data.length, null));
        stream.release();
    }

    @Test
    void testMessage() {
        Pointer application = Vst3Module.application.pointer();
        Memory name = new Memory(Com.STRING128);
        assertEquals(Com.kResultOk, Com.call(application, 3, name));
        assertEquals("vavi-sound-vst", Com.getString16(name, 0, 128));

        PointerByReference result = new PointerByReference();
        byte[] iid = Com.IMessage.toArray();
        assertEquals(Com.kResultOk, Com.call(application, 4, iid, iid, result));
        Pointer message = result.getValue();
        Com.call(message, 4, "hello");
        assertEquals("hello", Com.callPointer(message, 3).getString(0));

        Pointer attributes = Com.callPointer(message, 5);
        assertEquals(Com.kResultOk, Com.call(attributes, 3, "int", 0x123456789abcdefL));
        LongByReference l = new LongByReference();
        assertEquals(Com.kResultOk, Com.call(attributes, 4, "int", l));
        assertEquals(0x123456789abcdefL, l.getValue());

        assertEquals(Com.kResultOk, Com.call(attributes, 5, "float", 0.25));
        Memory d = new Memory(8);
        assertEquals(Com.kResultOk, Com.call(attributes, 6, "float", d));
        assertEquals(0.25, d.getDouble(0));
        assertEquals(Com.kResultFalse, Com.call(attributes, 6, "int", d), "of another type");

        Memory string = new Memory(100);
        Com.setString16(string, "音楽", 50);
        assertEquals(Com.kResultOk, Com.call(attributes, 7, "string", string));
        Memory read = new Memory(4); // for one character and the terminator
        assertEquals(Com.kResultOk, Com.call(attributes, 8, "string", read, 4));
        assertEquals("音", Com.getString16(read, 0, 2));

        byte[] data = {1, 2, 3};
        assertEquals(Com.kResultOk, Com.call(attributes, 9, "binary", data, data.length));
        IntByReference size = new IntByReference();
        assertEquals(Com.kResultOk, Com.call(attributes, 10, "binary", result, size));
        assertArrayEquals(data, result.getValue().getByteArray(0, size.getValue()));

        assertEquals(0, Com.call(message, 2));
    }

    @Test
    void testParameterChanges() {
        HostObjects.ParameterChanges changes = new HostObjects.ParameterChanges();
        Pointer p = changes.pointer();
        IntByReference id = new IntByReference(-2); // ids are unsigned
        IntByReference index = new IntByReference();
        Pointer queue = Com.callPointer(p, 5, id, index);
        assertEquals(0, index.getValue());
        assertEquals(-2, Com.call(queue, 3));
        assertEquals(Com.kResultOk, Com.call(queue, 6, 20, 0.75, index));
        assertEquals(Com.kResultOk, Com.call(queue, 6, 10, 0.5, index));
        assertEquals(0, index.getValue(), "in the order of the offsets");
        assertEquals(2, Com.call(queue, 4));
        Memory value = new Memory(8);
        assertEquals(Com.kResultOk, Com.call(queue, 5, 1, index, value));
        assertEquals(20, index.getValue());
        assertEquals(0.75, value.getDouble(0));
        assertEquals(Com.kInvalidArgument, Com.call(queue, 5, 2, index, value));

        assertEquals(queue, Com.callPointer(p, 5, id, index), "one queue per parameter");
        assertEquals(1, Com.call(p, 3));
        assertNull(Com.callPointer(p, 4, 1));
        changes.clear();
        assertEquals(0, Com.call(p, 3));
        changes.release();
    }

    @Test
    void testEvents() {
        HostObjects.EventList events = new HostObjects.EventList();
        events.addMidi(new byte[] {(byte) 0x91, 60, 127}, 5);
        events.addMidi(new byte[] {(byte) 0x91, 60, 0}, 6);
        events.addMidi(new byte[] {(byte) 0xf0, 1, 2, (byte) 0xf7}, 7);
        Pointer p = events.pointer();
        assertEquals(3, Com.call(p, 3));
        Memory event = new Memory(HostObjects.EventList.EVENT_SIZE);

        assertEquals(Com.kResultOk, Com.call(p, 4, 0, event));
        assertEquals(5, event.getInt(4));
        assertEquals(HostObjects.EventList.kNoteOnEvent, event.getShort(18));
        assertEquals(1, event.getShort(24));
        assertEquals(60, event.getShort(26));
        assertEquals(1f, event.getFloat(32));

        assertEquals(Com.kResultOk, Com.call(p, 4, 1, event));
        assertEquals(HostObjects.EventList.kNoteOffEvent, event.getShort(18), "velocity 0 is a note off");

        assertEquals(Com.kResultOk, Com.call(p, 4, 2, event));
        assertEquals(HostObjects.EventList.kDataEvent, event.getShort(18));
        assertArrayEquals(new byte[] {(byte) 0xf0, 1, 2, (byte) 0xf7},
                event.getPointer(32).getByteArray(0, event.getInt(24)));
        events.release();
    }

    @Test
    @EnabledOnOs(OS.MAC)
    @EnabledIf("localPropertiesExists")
    void testNative() {
        File file = new File(vst3);
        if (!Vst3Module.isModuleFile(file)) return;
        Vst3Module module = Vst3Module.open(file);
        assertFalse(module.getClasses().isEmpty());
        Vst3Plugin plugin = new Vst3Plugin(module, module.getClasses().getFirst(), new Vst3Host() {});
        try {
            plugin.start(44100, 512);
            plugin.sendMidi(new byte[] {(byte) 0x90, 60, 100}, 0);
            float[][] outputs = new float[plugin.getNumOutputs()][512];
            plugin.process(new float[plugin.getNumInputs()][512], outputs, 512);
            byte[] state = plugin.getState();
            assertNotNull(state);
            plugin.setState(state);
            plugin.idle();
        } finally {
            plugin.close();
        }
    }
}
