/*
 * Copyright (c) 2026 by Naohide Sano, All rights reserved.
 *
 * Programmed by Naohide Sano
 */

package vavi.sound.vst3;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import com.sun.jna.Function;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.PointerByReference;


/**
 * Calling the interfaces of VST 3, which are C++ objects in the manner of COM: the first word of
 * an object points at a table of functions, each taking the object as its first argument, and the
 * table starts with the three functions of {@code FUnknown}.
 * <p>
 * The slot numbers and struct offsets in this package are those of the 64 bit VST 3.7 SDK headers.
 *
 * @author <a href="mailto:umjammer@gmail.com">Naohide Sano</a> (nsano)
 * @version 0.00 2026-12-24 nsano initial version <br>
 */
final class Com {

    private Com() {}

    // tresult, as it is outside of Windows

    static final int kNoInterface = -1;
    static final int kResultOk = 0;
    static final int kResultFalse = 1;
    static final int kInvalidArgument = 2;
    static final int kNotImplemented = 3;

    /** a 16 byte interface or class id */
    record Id(ByteBuffer bytes) {

        static final int SIZE = 16;

        /** the four numbers of {@code DECLARE_CLASS_IID} */
        static Id of(int l1, int l2, int l3, int l4) {
            return new Id(ByteBuffer.allocate(SIZE).putInt(l1).putInt(l2).putInt(l3).putInt(l4).flip());
        }

        static Id at(Pointer p) {
            return new Id(ByteBuffer.wrap(p.getByteArray(0, SIZE)));
        }

        /** for an argument, valid as long as the call */
        byte[] toArray() {
            return bytes.array();
        }
    }

    static final Id FUnknown = Id.of(0x00000000, 0x00000000, 0xC0000000, 0x00000046);
    static final Id IPluginFactory2 = Id.of(0x0007B650, 0xF24B4C0B, 0xA464EDB9, 0xF00B2ABB);
    static final Id IPluginFactory3 = Id.of(0x4555A2AB, 0xC1234E57, 0x9B122910, 0x36878931);
    static final Id IComponent = Id.of(0xE831FF31, 0xF2D54301, 0x928EBBEE, 0x25697802);
    static final Id IAudioProcessor = Id.of(0x42043F99, 0xB7DA453C, 0xA569E79D, 0x9AAEC33D);
    static final Id IEditController = Id.of(0xDCD7BBE3, 0x7742448D, 0xA874AACC, 0x979C759E);
    static final Id IConnectionPoint = Id.of(0x70A4156F, 0x6E6E4026, 0x989148BF, 0xAA60D8D1);
    static final Id IMidiMapping = Id.of(0xDF0FF9F7, 0x49B74669, 0xB63AB732, 0x7ADBF5E5);
    static final Id IHostApplication = Id.of(0x58E595CC, 0xDB2D4969, 0x8B6AAF8C, 0x36A664E5);
    static final Id IComponentHandler = Id.of(0x93A0BEA3, 0x0BD045DB, 0x8E890B0C, 0xC1E46AC6);
    static final Id IComponentHandler2 = Id.of(0xF040B4B3, 0xA36045EC, 0xABCDC045, 0xB4D5A2CC);
    static final Id IMessage = Id.of(0x936F033B, 0xC6C047DB, 0xBB0882F8, 0x13C1E613);
    static final Id IAttributeList = Id.of(0x1E5F0AEB, 0xCC7F4533, 0xA2544011, 0x38AD5EE4);
    static final Id IBStream = Id.of(0xC3BF6EA2, 0x30994752, 0x9B6BF990, 0x1EE33E9B);
    static final Id IParamValueQueue = Id.of(0x01263A18, 0xED074F6F, 0x98C9D356, 0x4686F9BA);
    static final Id IParameterChanges = Id.of(0xA4779663, 0x0BB64A56, 0xB44384A8, 0x466FEB9D);
    static final Id IEventList = Id.of(0x3A2C4214, 0x346349FE, 0xB2C4F397, 0xB9695A44);
    static final Id IPlugFrame = Id.of(0x367FAF01, 0xAFA94693, 0x8D4DA2A0, 0xED0882A3);

    // calls

    static Function method(Pointer object, int slot) {
        return Function.getFunction(object.getPointer(0).getPointer((long) slot * Native.POINTER_SIZE));
    }

    private static Object[] arguments(Pointer object, Object[] args) {
        Object[] all = new Object[args.length + 1];
        all[0] = object;
        System.arraycopy(args, 0, all, 1, args.length);
        return all;
    }

    static int call(Pointer object, int slot, Object... args) {
        return method(object, slot).invokeInt(arguments(object, args));
    }

    static double callDouble(Pointer object, int slot, Object... args) {
        return method(object, slot).invokeDouble(arguments(object, args));
    }

    static Pointer callPointer(Pointer object, int slot, Object... args) {
        return method(object, slot).invokePointer(arguments(object, args));
    }

    /** @return the interface, to be released, or null when the object does not have it */
    static Pointer query(Pointer object, Id iid) {
        PointerByReference result = new PointerByReference();
        return call(object, 0, iid.toArray(), result) == kResultOk ? result.getValue() : null;
    }

    static void release(Pointer object) {
        if (object != null) call(object, 2);
    }

    // strings

    /** the size of a {@code String128} */
    static final int STRING128 = 256;

    /** a UTF-16 string of at most {@code max} characters, terminated or not */
    static String getString16(Pointer p, long offset, int max) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < max; i++) {
            char c = (char) p.getShort(offset + i * 2L); // JNA's own char is a wchar_t
            if (c == 0) break;
            sb.append(c);
        }
        return sb.toString();
    }

    /** cuts the string to fit in {@code max} characters, the terminator included */
    static void setString16(Pointer p, String value, int max) {
        int length = Math.min(value.length(), max - 1);
        for (int i = 0; i < length; i++) {
            p.setShort(i * 2L, (short) value.charAt(i));
        }
        p.setShort(length * 2L, (short) 0);
    }

    /** a UTF-8 string in a field of {@code size} bytes, terminated or not */
    static String getString8(Pointer p, long offset, int size) {
        byte[] bytes = p.getByteArray(offset, size);
        int length = 0;
        while (length < size && bytes[length] != 0) length++;
        return new String(bytes, 0, length, StandardCharsets.UTF_8);
    }
}
