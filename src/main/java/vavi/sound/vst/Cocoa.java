/*
 * Copyright (c) 2026 by Naohide Sano, All rights reserved.
 *
 * Programmed by Naohide Sano
 */

package vavi.sound.vst;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.Queue;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import com.sun.jna.Callback;
import com.sun.jna.CallbackThreadInitializer;
import com.sun.jna.Function;
import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.sun.jna.Structure.FieldOrder;

import static java.lang.System.getLogger;


/**
 * The little of Cocoa a VST host needs: the main thread, and a window with an {@code NSView}
 * for a plug-in to put its editor in. AWT does not hand out the views of its own windows.
 *
 * @author <a href="mailto:umjammer@gmail.com">Naohide Sano</a> (nsano)
 * @version 0.00 2026-12-24 nsano initial version <br>
 */
public final class Cocoa {

    private static final Logger logger = getLogger(Cocoa.class.getName());

    private Cocoa() {}

    // main thread

    /** {@code dispatch_function_t} */
    public interface DispatchFunction extends Callback {
        void invoke(Pointer context);
    }

    private static final NativeLibrary system = NativeLibrary.getInstance("System");
    private static final Pointer mainQueue = system.getGlobalVariableAddress("_dispatch_main_q");
    private static final Function dispatchAsync = system.getFunction("dispatch_async_f");

    private static final Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();

    /** one for all tasks, held here because the native side does not keep it from being collected */
    private static final DispatchFunction runner = context -> {
        Runnable task = tasks.poll();
        if (task == null) return;
        try {
            task.run();
        } catch (Throwable t) { // must not get out into native code
            logger.log(Level.ERROR, "task on the main thread failed", t);
        }
    };

    static {
        // stays attached, plug-ins call back from inside of a task. as a daemon, not to keep the jvm alive
        Native.setCallbackThreadInitializer(runner, new CallbackThreadInitializer(true, false, "main thread"));
    }

    /** runs a task on the AppKit main thread, in order, without waiting for it */
    public static void runOnMainThread(Runnable task) {
        tasks.add(task);
        dispatchAsync.invokeVoid(new Object[] {mainQueue, null, runner});
    }

    private static final Function isMainThread = system.getFunction("pthread_main_np");

    /** how long the main thread may be busy with something else, in seconds */
    private static final int TIMEOUT = 10;

    /**
     * Runs a task on the main thread and waits for it.
     * <p>
     * The {@code java} command keeps an event loop on the main thread, with awt or without. A jvm
     * embedded in another program may not have one, which is an error here rather than a hang.
     *
     * @throws IllegalStateException the main thread does not take tasks
     */
    public static <T> T callOnMainThread(Callable<T> task) throws Exception {
        if (isMainThread.invokeInt(new Object[0]) != 0) return task.call();

        FutureTask<T> future = new FutureTask<>(task);
        CountDownLatch started = new CountDownLatch(1);
        runOnMainThread(() -> {
            started.countDown();
            future.run();
        });
        if (!started.await(TIMEOUT, TimeUnit.SECONDS)) {
            future.cancel(false);
            throw new IllegalStateException("the main thread does not run an event loop");
        }
        try {
            return future.get(); // loading may take its time
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Exception cause) throw cause;
            throw e;
        }
    }

    // objective-c

    @FieldOrder({"width", "height"})
    public static class NSSize extends Structure implements Structure.ByValue {
        public double width, height;
    }

    @FieldOrder({"x", "y", "width", "height"})
    public static class NSRect extends Structure implements Structure.ByValue {
        public double x, y, width, height;
    }

    private static final NativeLibrary objc = NativeLibrary.getInstance("objc");
    private static final Function getClass = objc.getFunction("objc_getClass");
    private static final Function selector = objc.getFunction("sel_registerName");
    private static final Function msgSend = objc.getFunction("objc_msgSend");

    private static Object send(Class<?> type, Pointer receiver, String name, Object... args) {
        Object[] all = new Object[args.length + 2];
        all[0] = receiver;
        all[1] = selector.invokePointer(new Object[] {name});
        System.arraycopy(args, 0, all, 2, args.length);
        return msgSend.invoke(type, all);
    }

    private static Pointer classOf(String name) {
        return getClass.invokePointer(new Object[] {name});
    }

    /** a plain titled window. everything here is to be called on the main thread */
    public static final class Window {

        static {
            NativeLibrary.getInstance("AppKit");
        }

        private static final long TITLED = 1;
        private static final long CLOSABLE = 1 << 1;
        private static final long BUFFERED = 2;

        private final Pointer window;

        public Window(String title, int width, int height) {
            NSRect rect = new NSRect();
            rect.width = width;
            rect.height = height;
            window = (Pointer) send(Pointer.class,
                    (Pointer) send(Pointer.class, classOf("NSWindow"), "alloc"),
                    "initWithContentRect:styleMask:backing:defer:",
                    rect, TITLED | CLOSABLE, BUFFERED, (byte) 0);
            // or the close button would free it behind our back
            send(void.class, window, "setReleasedWhenClosed:", (byte) 0);
            send(void.class, window, "setTitle:",
                    send(Pointer.class, classOf("NSString"), "stringWithUTF8String:", Native.toByteArray(title, "UTF-8")));
        }

        /** the {@code NSView*} an editor goes into */
        public Pointer getContentView() {
            return (Pointer) send(Pointer.class, window, "contentView");
        }

        public void setSize(int width, int height) {
            NSSize size = new NSSize();
            size.width = width;
            size.height = height;
            send(void.class, window, "setContentSize:", size);
        }

        public void show() {
            send(void.class, window, "center");
            toFront();
        }

        public void toFront() {
            send(void.class, window, "makeKeyAndOrderFront:", (Pointer) null);
        }

        /** whether the user has closed it, as opposed to having hidden the whole application */
        public boolean isClosed() {
            boolean visible = (byte) send(byte.class, window, "isVisible") != 0;
            Pointer app = (Pointer) send(Pointer.class, classOf("NSApplication"), "sharedApplication");
            boolean hidden = (byte) send(byte.class, app, "isHidden") != 0;
            return !visible && !hidden;
        }

        public void dispose() {
            send(void.class, window, "close");
            send(void.class, window, "release");
        }
    }
}
