/*
 * Copyright (c) 2026 by Naohide Sano, All rights reserved.
 *
 * Programmed by Naohide Sano
 */

package vavi.sound.vst3;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.sun.jna.Function;
import com.sun.jna.Memory;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Platform;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.PointerByReference;
import vavi.sound.vst3.Com.Id;


/**
 * A loaded {@code .vst3} bundle, which holds one plug-in or many.
 * <p>
 * A module stays loaded for the life of the process, once it is. Unloading is where plug-ins
 * crash, because their threads, timers and Objective-C classes are still around.
 * <p>
 * This is for macOS only so far. To be used on the main thread.
 *
 * @author <a href="mailto:umjammer@gmail.com">Naohide Sano</a> (nsano)
 * @version 0.00 2026-12-24 nsano initial version <br>
 */
public final class Vst3Module {

    /** a plug-in in a module */
    public static final class PluginClass {

        final Id id;
        private final String name;
        private final String vendor;
        private final String subCategories;

        private PluginClass(Id id, String name, String vendor, String subCategories) {
            this.id = id;
            this.name = name;
            this.vendor = vendor;
            this.subCategories = subCategories;
        }

        public String getName() {
            return name;
        }

        public String getVendor() {
            return vendor;
        }

        /** e.g. "Fx|Reverb", empty when the plug-in does not say */
        public String getSubCategories() {
            return subCategories;
        }

        public boolean isInstrument() {
            return subCategories.contains("Instrument");
        }

        @Override public String toString() {
            return name;
        }
    }

    private static final Map<File, Vst3Module> modules = new HashMap<>();

    static final HostObjects.Application application = new HostObjects.Application("vavi-sound-vst");

    private final File file;
    private final Pointer factory;
    private final List<PluginClass> classes = new ArrayList<>();

    /** whether a path looks like something this can load, by its name alone */
    public static boolean isModuleFile(File file) {
        return file.isDirectory() && file.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".vst3");
    }

    /** loads a bundle, or returns it if it already is */
    public static synchronized Vst3Module open(File file) {
        if (!Platform.isMac()) throw new Vst3Exception("vst3 is supported on macOS only");
        try {
            File key = file.getCanonicalFile();
            Vst3Module module = modules.get(key);
            if (module == null) {
                try (Signals ignored = new Signals()) {
                    module = new Vst3Module(key);
                }
                modules.put(key, module);
            }
            return module;
        } catch (IOException e) {
            throw new Vst3Exception("cannot open " + file + ": " + e.getMessage());
        }
    }

    private Vst3Module(File file) {
        this.file = file;

        NativeLibrary cf = NativeLibrary.getInstance("CoreFoundation");
        byte[] path = file.getPath().getBytes(StandardCharsets.UTF_8);
        Pointer url = cf.getFunction("CFURLCreateFromFileSystemRepresentation")
                .invokePointer(new Object[] {null, path, (long) path.length, (byte) 1});
        if (url == null) throw new Vst3Exception("not a path: " + file);
        Pointer bundle = cf.getFunction("CFBundleCreate").invokePointer(new Object[] {null, url});
        cf.getFunction("CFRelease").invokeVoid(new Object[] {url});
        if (bundle == null) throw new Vst3Exception("not a bundle: " + file);
        if ((byte) cf.getFunction("CFBundleLoadExecutable").invoke(byte.class, new Object[] {bundle}) == 0) {
            throw new Vst3Exception("cannot load the executable, is it for " + System.getProperty("os.arch")
                    + "?: " + file);
        }

        // the bundle is for the plug-in to find its resources with
        Function entry = function(cf, bundle, "bundleEntry");
        if (entry != null && (byte) entry.invoke(byte.class, new Object[] {bundle}) == 0) {
            throw new Vst3Exception("bundleEntry failed: " + file);
        }
        Function getFactory = function(cf, bundle, "GetPluginFactory");
        if (getFactory == null) throw new Vst3Exception("not a VST 3 plug-in, no GetPluginFactory: " + file);
        this.factory = getFactory.invokePointer(new Object[0]);
        if (factory == null) throw new Vst3Exception("no plug-in factory: " + file);

        Pointer factory3 = Com.query(factory, Com.IPluginFactory3);
        if (factory3 != null) {
            Com.call(factory3, 9, application.pointer()); // setHostContext
            Com.release(factory3);
        }
        readClasses();
    }

    private static Function function(NativeLibrary cf, Pointer bundle, String name) {
        int kCFStringEncodingUTF8 = 0x08000100;
        Pointer string = cf.getFunction("CFStringCreateWithCString")
                .invokePointer(new Object[] {null, name, kCFStringEncodingUTF8});
        Pointer pointer = cf.getFunction("CFBundleGetFunctionPointerForName")
                .invokePointer(new Object[] {bundle, string});
        cf.getFunction("CFRelease").invokeVoid(new Object[] {string});
        return pointer == null ? null : Function.getFunction(pointer);
    }

    private void readClasses() {
        Memory factoryInfo = new Memory(452);
        factoryInfo.clear();
        Com.call(factory, 3, factoryInfo); // getFactoryInfo
        String factoryVendor = Com.getString8(factoryInfo, 0, 64);

        Pointer factory2 = Com.query(factory, Com.IPluginFactory2);
        int count = Com.call(factory, 4); // countClasses
        for (int i = 0; i < count; i++) {
            Memory info = new Memory(440); // PClassInfo2, which starts with PClassInfo
            info.clear();
            boolean extended = factory2 != null && Com.call(factory2, 7, i, info) == Com.kResultOk;
            if (!extended && Com.call(factory, 5, i, info) != Com.kResultOk) continue;
            if (!Com.getString8(info, 20, 32).equals("Audio Module Class")) continue; // a controller for one
            String vendor = extended ? Com.getString8(info, 248, 64) : "";
            classes.add(new PluginClass(Id.at(info), Com.getString8(info, 52, 64),
                    vendor.isEmpty() ? factoryVendor : vendor,
                    extended ? Com.getString8(info, 120, 128) : ""));
        }
        Com.release(factory2);
    }

    public File getFile() {
        return file;
    }

    /** the plug-ins in here */
    public List<PluginClass> getClasses() {
        return List.copyOf(classes);
    }

    /** @return the object, to be released, or null */
    Pointer createInstance(Id cid, Id iid) {
        PointerByReference result = new PointerByReference();
        int r = Com.call(factory, 6, cid.toArray(), iid.toArray(), result);
        return r == Com.kResultOk ? result.getValue() : null;
    }

    @Override public String toString() {
        return "Vst3Module[" + file.getName() + "]";
    }
}
