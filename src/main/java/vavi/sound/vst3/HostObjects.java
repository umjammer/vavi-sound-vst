/*
 * Copyright (c) 2026 by Naohide Sano, All rights reserved.
 *
 * Programmed by Naohide Sano
 */

package vavi.sound.vst3;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.sun.jna.Memory;
import com.sun.jna.Pointer;
import vavi.sound.vst3.Com.Id;

import static vavi.sound.vst3.Com.kInvalidArgument;
import static vavi.sound.vst3.Com.kNoInterface;
import static vavi.sound.vst3.Com.kNotImplemented;
import static vavi.sound.vst3.Com.kResultFalse;
import static vavi.sound.vst3.Com.kResultOk;


/**
 * The interfaces a host has to have for its plug-ins.
 *
 * @author <a href="mailto:umjammer@gmail.com">Naohide Sano</a> (nsano)
 * @version 0.00 2026-12-24 nsano initial version <br>
 */
final class HostObjects {

    private HostObjects() {}

    private static String string8(long address) {
        return new Pointer(address).getString(0, "UTF-8");
    }

    /** many out arguments are optional */
    private static void setInt(long address, int value) {
        if (address != 0) new Pointer(address).setInt(0, value);
    }

    private static void setLong(long address, long value) {
        if (address != 0) new Pointer(address).setLong(0, value);
    }

    /** {@code IHostApplication}, what a plug-in is initialized with */
    static final class Application extends HostObject {

        private static final Table<Application> TABLE = new Table<>(Application.class, Com.IHostApplication)
                .method((self, name, b, c) -> {
                    Com.setString16(new Pointer(name), self.name, 128);
                    return kResultOk;
                })
                .method((self, cid, iid, result) -> {
                    Id id = Id.at(new Pointer(cid));
                    HostObject object = id.equals(Com.IMessage) ? new Message()
                            : id.equals(Com.IAttributeList) ? new Attributes() : null;
                    new Pointer(result).setPointer(0, object == null ? null : object.pointer());
                    return object == null ? kNoInterface : kResultOk; // java's reference becomes the plug-in's
                });

        private final String name;

        Application(String name) {
            super(TABLE);
            this.name = name;
        }
    }

    /** {@code IMessage}, what the two halves of a plug-in send each other */
    static final class Message extends HostObject {

        private static final Table<Message> TABLE = new Table<>(Message.class, Com.IMessage)
                .method((self, a, b, c) -> Pointer.nativeValue(self.id))
                .method((self, id, b, c) -> {
                    self.id = id == 0 ? null : terminated(string8(id));
                    return 0;
                })
                .method((self, a, b, c) -> Pointer.nativeValue(self.attributes.pointer()));

        private static Memory terminated(String value) {
            byte[] bytes = com.sun.jna.Native.toByteArray(value, "UTF-8");
            Memory memory = new Memory(bytes.length);
            memory.write(0, bytes, 0, bytes.length);
            return memory;
        }

        private Memory id;
        private final Attributes attributes = new Attributes();

        Message() {
            super(TABLE);
        }

        @Override void dispose() {
            attributes.release();
        }
    }

    /** {@code IAttributeList} */
    static final class Attributes extends HostObject {

        private static final Table<Attributes> TABLE = new Table<>(Attributes.class, Com.IAttributeList)
                .method((self, id, value, c) -> self.set(id, value))
                .method((self, id, result, c) -> {
                    if (!(self.get(id) instanceof Long value)) return kResultFalse;
                    setLong(result, value);
                    return kResultOk;
                })
                .doubleMethod((self, id, value, c) -> self.set(id, value))
                .method((self, id, result, c) -> {
                    if (!(self.get(id) instanceof Double value)) return kResultFalse;
                    new Pointer(result).setDouble(0, value);
                    return kResultOk;
                })
                .method((self, id, value, c) ->
                        self.set(id, Com.getString16(new Pointer(value), 0, Integer.MAX_VALUE)))
                .method((self, id, result, size) -> {
                    if (!(self.get(id) instanceof String value)) return kResultFalse;
                    int max = (int) size / 2;
                    if (max <= 0) return kInvalidArgument;
                    Com.setString16(new Pointer(result), value, max);
                    return kResultOk;
                })
                .method((self, id, data, size) -> {
                    int length = (int) size;
                    if (length < 0 || data == 0 && length > 0) return kInvalidArgument;
                    return self.set(id, new Binary(length, length == 0 ? null : copy(new Pointer(data), length)));
                })
                .method((self, id, result, size) -> {
                    if (!(self.get(id) instanceof Binary value)) {
                        setInt(size, 0);
                        return kResultFalse;
                    }
                    new Pointer(result).setPointer(0, value.data);
                    setInt(size, value.size);
                    return kResultOk;
                });

        /** kept in native memory, because the reader is given its address */
        private record Binary(int size, Memory data) {}

        private static Memory copy(Pointer data, int size) {
            Memory memory = new Memory(size);
            memory.write(0, data.getByteArray(0, size), 0, size);
            return memory;
        }

        private final Map<String, Object> values = new HashMap<>();

        Attributes() {
            super(TABLE);
        }

        private synchronized long set(long id, Object value) {
            if (id == 0) return kInvalidArgument;
            values.put(string8(id), value);
            return kResultOk;
        }

        private synchronized Object get(long id) {
            return id == 0 ? null : values.get(string8(id));
        }
    }

    /** {@code IBStream} in memory, what the state of a plug-in is written to and read from */
    static final class Stream extends HostObject {

        private static final Table<Stream> TABLE = new Table<>(Stream.class, Com.IBStream)
                .method((self, buffer, size, result) -> {
                    int count = Math.clamp(self.size - self.position, 0, Math.max(0, (int) size));
                    if (count > 0) new Pointer(buffer).write(0, self.data, self.position, count);
                    self.position += count;
                    setInt(result, count);
                    return kResultOk;
                })
                .method((self, buffer, size, result) -> {
                    int count = (int) size;
                    if (count < 0) return kInvalidArgument;
                    int end = Math.addExact(self.position, count);
                    if (end > self.data.length) {
                        self.data = Arrays.copyOf(self.data, (int) Math.min(Integer.MAX_VALUE - 8, end * 2L));
                    }
                    if (count > 0) new Pointer(buffer).read(0, self.data, self.position, count);
                    self.position = end;
                    self.size = Math.max(self.size, end);
                    setInt(result, count);
                    return kResultOk;
                })
                .method((self, offset, mode, result) -> {
                    long position = offset + switch ((int) mode) {
                        case 0 -> 0;
                        case 1 -> self.position;
                        case 2 -> self.size;
                        default -> Long.MIN_VALUE / 2;
                    };
                    if (position < 0 || position > Integer.MAX_VALUE) return kInvalidArgument;
                    self.position = (int) position;
                    setLong(result, position);
                    return kResultOk;
                })
                .method((self, result, b, c) -> {
                    setLong(result, self.position);
                    return kResultOk;
                });

        private byte[] data;
        private int size;
        private int position;

        Stream(byte[] data) {
            super(TABLE);
            this.data = data.clone();
            this.size = data.length;
        }

        byte[] toByteArray() {
            return Arrays.copyOf(data, size);
        }

        void rewind() {
            position = 0;
        }
    }

    /** {@code IParamValueQueue}, the values of one parameter in one block */
    static final class ValueQueue extends HostObject {

        private static final Table<ValueQueue> TABLE = new Table<>(ValueQueue.class, Com.IParamValueQueue)
                .method((self, a, b, c) -> self.id)
                .method((self, a, b, c) -> self.count)
                .method((self, index, offset, value) -> {
                    int i = (int) index;
                    if (i < 0 || i >= self.count) return kInvalidArgument;
                    setInt(offset, self.offsets[i]);
                    new Pointer(value).setDouble(0, self.values[i]);
                    return kResultOk;
                })
                .doubleMethod((self, offset, value, index) -> {
                    setInt(index, self.add((int) offset, value));
                    return kResultOk;
                });

        int id;
        int count;
        private int[] offsets = new int[4];
        private double[] values = new double[4];

        ValueQueue() {
            super(TABLE);
        }

        int add(int offset, double value) {
            if (count == offsets.length) {
                offsets = Arrays.copyOf(offsets, count * 2);
                values = Arrays.copyOf(values, count * 2);
            }
            int index = count; // sorted by offset
            while (index > 0 && offsets[index - 1] > offset) {
                offsets[index] = offsets[index - 1];
                values[index] = values[index - 1];
                index--;
            }
            offsets[index] = offset;
            values[index] = value;
            count++;
            return index;
        }

        double last() {
            return values[count - 1];
        }
    }

    /** {@code IParameterChanges}, the parameters that change in one block. reused block by block */
    static final class ParameterChanges extends HostObject {

        private static final Table<ParameterChanges> TABLE =
                new Table<>(ParameterChanges.class, Com.IParameterChanges)
                .method((self, a, b, c) -> self.count)
                .method((self, index, b, c) -> {
                    int i = (int) index;
                    return i < 0 || i >= self.count ? 0 : Pointer.nativeValue(self.queues.get(i).pointer());
                })
                .method((self, id, index, c) -> {
                    int i = self.indexOf(new Pointer(id).getInt(0));
                    setInt(index, i);
                    return Pointer.nativeValue(self.queues.get(i).pointer());
                });

        private final List<ValueQueue> queues = new ArrayList<>();
        int count;

        ParameterChanges() {
            super(TABLE);
        }

        void clear() {
            count = 0;
        }

        private int indexOf(int id) {
            for (int i = 0; i < count; i++) {
                if (queues.get(i).id == id) return i;
            }
            if (count == queues.size()) queues.add(new ValueQueue());
            ValueQueue queue = queues.get(count);
            queue.id = id;
            queue.count = 0;
            return count++;
        }

        ValueQueue queue(int id) {
            return queues.get(indexOf(id));
        }

        ValueQueue get(int index) {
            return queues.get(index);
        }

        @Override void dispose() {
            queues.forEach(HostObject::release);
        }
    }

    /** {@code IEventList}, the notes of one block. reused block by block */
    static final class EventList extends HostObject {

        /** {@code sizeof(Event)} */
        static final int EVENT_SIZE = 48;

        static final int kNoteOnEvent = 0;
        static final int kNoteOffEvent = 1;
        static final int kDataEvent = 2;
        static final int kPolyPressureEvent = 3;

        private static final Table<EventList> TABLE = new Table<>(EventList.class, Com.IEventList)
                .method((self, a, b, c) -> self.count)
                .method((self, index, result, c) -> {
                    int i = (int) index;
                    if (i < 0 || i >= self.count) return kInvalidArgument;
                    new Pointer(result).write(0, self.events.get(i), 0, EVENT_SIZE);
                    return kResultOk;
                })
                .method((self, event, b, c) -> {
                    self.add(new Pointer(event).getByteArray(0, EVENT_SIZE));
                    return kResultOk;
                });

        private final List<byte[]> events = new ArrayList<>();
        /** what the sysex events point at */
        private final List<Memory> dumps = new ArrayList<>();
        private int count;

        EventList() {
            super(TABLE);
        }

        void clear() {
            events.clear();
            dumps.clear();
            count = 0;
        }

        void add(byte[] event) {
            events.add(event);
            count = events.size();
        }

        /** @param message a note on, note off, poly pressure or sysex; anything else is not an event */
        void addMidi(byte[] message, int offset) {
            var b = java.nio.ByteBuffer.allocate(EVENT_SIZE).order(java.nio.ByteOrder.nativeOrder());
            b.putInt(4, offset);
            b.putShort(16, (short) 1); // kIsLive
            int status = message[0] & 0xf0;
            if ((message[0] & 0xff) == 0xf0) {
                Memory dump = new Memory(message.length);
                dump.write(0, message, 0, message.length);
                dumps.add(dump);
                b.putShort(18, (short) kDataEvent);
                b.putInt(24, message.length);
                b.putLong(32, Pointer.nativeValue(dump));
            } else {
                b.putShort(24, (short) (message[0] & 0x0f));
                b.putShort(26, message[1]);
                float value = message[2] / 127f;
                if (status == 0x90 && message[2] != 0) {
                    b.putShort(18, (short) kNoteOnEvent);
                    b.putFloat(32, value);
                    b.putInt(40, -1); // no note id
                } else if (status == 0xa0) {
                    b.putShort(18, (short) kPolyPressureEvent);
                    b.putFloat(28, value);
                    b.putInt(32, -1);
                } else {
                    b.putShort(18, (short) kNoteOffEvent);
                    b.putFloat(28, status == 0x80 ? value : 0);
                    b.putInt(32, -1);
                }
            }
            add(b.array());
        }
    }

    /** {@code IComponentHandler}, whom a plug-in tells what its user does in the editor */
    static final class ComponentHandler extends HostObject {

        private static final Table<ComponentHandler> TABLE =
                new Table<>(ComponentHandler.class, Com.IComponentHandler)
                .method((self, id, b, c) -> kResultOk) // beginEdit
                .doubleMethod((self, id, value, c) -> {
                    self.plugin.performEdit((int) id, value);
                    return kResultOk;
                })
                .method((self, id, b, c) -> kResultOk) // endEdit
                .method((self, flags, b, c) -> {
                    self.plugin.requestRestart((int) flags);
                    return kResultOk;
                });

        private final Vst3Plugin plugin;
        private final ComponentHandler2 handler2 = new ComponentHandler2();

        ComponentHandler(Vst3Plugin plugin) {
            super(TABLE);
            this.plugin = plugin;
        }

        @Override HostObject sibling(Id iid) {
            return iid.equals(Com.IComponentHandler2) ? handler2 : null;
        }

        @Override void dispose() {
            handler2.release();
        }
    }

    /** {@code IComponentHandler2}, nothing of which matters here, but some plug-ins insist on it */
    static final class ComponentHandler2 extends HostObject {

        private static final Table<ComponentHandler2> TABLE =
                new Table<>(ComponentHandler2.class, Com.IComponentHandler2)
                .method((self, state, b, c) -> kResultOk) // setDirty
                .method((self, name, b, c) -> kNotImplemented) // requestOpenEditor
                .method((self, a, b, c) -> kResultOk) // startGroupEdit
                .method((self, a, b, c) -> kResultOk); // finishGroupEdit

        ComponentHandler2() {
            super(TABLE);
        }
    }

    /** {@code IConnectionPoint}, what stands for one half of a plug-in to the other */
    static final class Connection extends HostObject {

        private static final Table<Connection> TABLE = new Table<>(Connection.class, Com.IConnectionPoint)
                .method((self, other, b, c) -> kResultOk) // connect
                .method((self, other, b, c) -> kResultOk) // disconnect
                .method((self, message, b, c) -> message == 0 ? kInvalidArgument
                        : self.plugin.send(self.target, new Pointer(message)));

        private final Vst3Plugin plugin;
        private final Pointer target;

        Connection(Vst3Plugin plugin, Pointer target) {
            super(TABLE);
            this.plugin = plugin;
            this.target = target;
        }
    }

    /** {@code IPlugFrame}, whom an editor asks for another size */
    static final class PlugFrame extends HostObject {

        private static final Table<PlugFrame> TABLE = new Table<>(PlugFrame.class, Com.IPlugFrame)
                .method((self, view, rect, c) ->
                        self.plugin.resizeView(new Pointer(view), new Pointer(rect)) ? kResultOk : kResultFalse);

        private final Vst3Plugin plugin;

        PlugFrame(Vst3Plugin plugin) {
            super(TABLE);
            this.plugin = plugin;
        }
    }
}
