/*
 * Copyright (c) 2026 by Naohide Sano, All rights reserved.
 *
 * Programmed by Naohide Sano
 */

package vavi.sound.vst;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import org.urish.jnavst.VstPlugin;
import vavi.sound.vst3.Vst3Module;

import static java.lang.System.getLogger;


/**
 * A VST 2 plug-in or a VST 3 module that is installed in this mac.
 *
 * @param archs what the binary is built for, in the spelling of {@code lipo}
 *
 * @author <a href="mailto:umjammer@gmail.com">Naohide Sano</a> (nsano)
 * @version 0.00 2026-12-24 nsano initial version <br>
 */
public record InstalledPlugin(File file, Set<String> archs) {

    private static final Logger logger = getLogger(InstalledPlugin.class.getName());

    public boolean isVst3() {
        return Vst3Module.isModuleFile(file);
    }

    /** whether it is built for the architecture of this jvm */
    public boolean isLoadable() {
        return archs.contains(System.getProperty("os.arch").equals("aarch64") ? "arm64" : "x86_64");
    }

    /** the file name without the extension */
    public String name() {
        return file.getName().replaceFirst("\\.vst3?$", "");
    }

    @Override public String toString() {
        return name() + (isVst3() ? " (VST3)" : "");
    }

    /** all there are, in the order of their names */
    public static List<InstalledPlugin> findAll() {
        List<InstalledPlugin> result = new ArrayList<>();
        for (Path parent : List.of(Path.of(System.getProperty("user.home")), Path.of("/"))) {
            for (String type : List.of("VST", "VST3")) {
                scan(parent.resolve("Library/Audio/Plug-Ins").resolve(type).toFile(), 3, result);
            }
        }
        result.sort(Comparator.comparing(InstalledPlugin::toString, String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    /**
     * Finds one this jvm can load, VST 3 before VST 2.
     *
     * @param name the {@link #name()}, ignoring case. an extension chooses between VST 2 and 3
     */
    public static Optional<InstalledPlugin> find(String name) {
        return findAll().stream()
                .filter(InstalledPlugin::isLoadable)
                .filter(p -> p.name().equalsIgnoreCase(name) || p.file.getName().equalsIgnoreCase(name))
                .max(Comparator.comparing(InstalledPlugin::isVst3));
    }

    /** vendors make folders of their own, but there is nothing to look for inside a bundle */
    private static void scan(File file, int depth, List<InstalledPlugin> result) {
        try {
            file = file.getCanonicalFile(); // there are links, too
        } catch (IOException e) {
            logger.log(Level.WARNING, "cannot scan " + file, e);
            return;
        }
        if (!file.isDirectory()) return;
        if (VstPlugin.isPluginFile(file) || Vst3Module.isModuleFile(file)) {
            result.add(new InstalledPlugin(file, archsOf(file)));
            return;
        }
        File[] children = depth > 0 ? file.listFiles() : null;
        if (children == null) return;
        for (File child : children) scan(child, depth - 1, result);
    }

    /** reads the architectures out of the mach-o header */
    private static Set<String> archsOf(File bundle) {
        Set<String> archs = new TreeSet<>();
        File[] binaries = new File(bundle, "Contents/MacOS").listFiles(f -> f.isFile() && !f.isHidden());
        if (binaries == null || binaries.length == 0) return archs;
        try (DataInputStream in = new DataInputStream(Files.newInputStream(binaries[0].toPath()))) {
            int magic = in.readInt();
            if (magic == 0xcafebabe) { // universal, big endian
                int count = in.readInt();
                for (int i = 0; i < count; i++) {
                    archs.add(archName(in.readInt()));
                    in.skipNBytes(16);
                }
            } else { // thin, little endian
                archs.add(archName(Integer.reverseBytes(in.readInt())));
            }
        } catch (IOException e) {
            logger.log(Level.WARNING, "cannot read " + binaries[0], e);
        }
        return archs;
    }

    private static String archName(int cpuType) {
        return switch (cpuType) {
            case 0x0100000c -> "arm64";
            case 0x01000007 -> "x86_64";
            case 7 -> "i386";
            case 18 -> "ppc";
            default -> "0x%x".formatted(cpuType);
        };
    }
}
