/*
 * Copyright (c) 2026 by Naohide Sano, All rights reserved.
 *
 * Programmed by Naohide Sano
 */

package vavi.sound.vst3;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.jna.Callback;
import com.sun.jna.CallbackReference;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import vavi.sound.vst3.Com.Id;

import static java.lang.System.getLogger;


/**
 * An object written in java that a plug-in can call.
 * <p>
 * There is one function table per class, not per object, because making a native function is
 * expensive and plug-ins ask for messages by the hundred. A function finds its java object by the
 * address it is called with.
 * <p>
 * An object lives until its reference count is 0. It starts with 1, which is java's, to be given
 * back with {@link #release()}.
 *
 * @author <a href="mailto:umjammer@gmail.com">Naohide Sano</a> (nsano)
 * @version 0.00 2026-12-24 nsano initial version <br>
 */
abstract class HostObject {

    private static final Logger logger = getLogger(HostObject.class.getName());

    /**
     * Every method of only integers and pointers, up to three. They are passed the same way
     * whatever their size, so the narrower ones have to be cast from what is declared here,
     * and those that are not there are garbage.
     */
    public interface IntegerFunction extends Callback {
        long invoke(Pointer self, long a, long b, long c);
    }

    /** every method with a double as the second argument, which is all there are with one */
    public interface DoubleFunction extends Callback {
        long invoke(Pointer self, long a, double b, long c);
    }

    interface IntegerMethod<T> {
        long call(T self, long a, long b, long c);
    }

    interface DoubleMethod<T> {
        long call(T self, long a, double b, long c);
    }

    /** the objects that are alive, by address */
    private static final Map<Long, HostObject> objects = new ConcurrentHashMap<>();

    /** the functions of an interface, to be added in the order of its declaration */
    static final class Table<T extends HostObject> {

        private final Class<T> type;
        private final Set<Id> ids;
        /** held for good, the native side does not keep them from being collected */
        private final List<Callback> functions = new ArrayList<>();
        private Memory memory;

        Table(Class<T> type, Id... ids) {
            this.type = type;
            this.ids = Set.of(ids);
            method((self, iid, result, c) -> self.query(new Pointer(iid), new Pointer(result)));
            method((self, a, b, c) -> self.addRef());
            method((self, a, b, c) -> self.release());
        }

        Table<T> method(IntegerMethod<T> method) {
            functions.add((IntegerFunction) (self, a, b, c) -> {
                try {
                    return method.call(find(self), a, b, c);
                } catch (Throwable t) { // must not get out into native code
                    return failed(t);
                }
            });
            return this;
        }

        Table<T> doubleMethod(DoubleMethod<T> method) {
            functions.add((DoubleFunction) (self, a, b, c) -> {
                try {
                    return method.call(find(self), a, b, c);
                } catch (Throwable t) {
                    return failed(t);
                }
            });
            return this;
        }

        private T find(Pointer self) {
            HostObject object = objects.get(Pointer.nativeValue(self));
            if (object == null) throw new IllegalStateException(type.getSimpleName() + " used after its release");
            return type.cast(object);
        }

        private long failed(Throwable t) {
            logger.log(Level.ERROR, type.getSimpleName() + " failed", t);
            return Com.kInvalidArgument;
        }

        private synchronized Pointer pointer() {
            if (memory == null) {
                memory = new Memory((long) functions.size() * Native.POINTER_SIZE);
                for (int i = 0; i < functions.size(); i++) {
                    memory.setPointer((long) i * Native.POINTER_SIZE,
                            CallbackReference.getFunctionPointer(functions.get(i)));
                }
            }
            return memory;
        }
    }

    private final Memory memory = new Memory(Native.POINTER_SIZE);
    private final AtomicInteger references = new AtomicInteger(1);
    private final Table<?> table;

    HostObject(Table<?> table) {
        this.table = table;
        memory.setPointer(0, table.pointer());
        objects.put(Pointer.nativeValue(memory), this);
    }

    final Pointer pointer() {
        return memory;
    }

    /** another interface that belongs to this object, null if there is none */
    HostObject sibling(Id iid) {
        return null;
    }

    /** the last reference is gone */
    void dispose() {
    }

    final int query(Pointer iid, Pointer result) {
        Id id = Id.at(iid);
        HostObject found = id.equals(Com.FUnknown) || table.ids.contains(id) ? this : sibling(id);
        result.setPointer(0, found == null ? null : found.pointer());
        if (found == null) return Com.kNoInterface;
        found.addRef();
        return Com.kResultOk;
    }

    final int addRef() {
        return references.incrementAndGet();
    }

    final int release() {
        int count = references.decrementAndGet();
        if (count == 0) {
            objects.remove(Pointer.nativeValue(memory));
            dispose();
        }
        return count;
    }
}
