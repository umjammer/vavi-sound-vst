/*
 * Copyright (c) 2026 by Naohide Sano, All rights reserved.
 *
 * Programmed by Naohide Sano
 */

package vavi.sound.vst;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;
import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.RowFilter;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableRowSorter;

import org.urish.jnavst.ERect;
import org.urish.jnavst.VstHost;
import org.urish.jnavst.VstPlugin;

import static java.lang.System.getLogger;


/**
 * Plays and controls the VST 2 plug-ins installed in this mac.
 * <p>
 * Double-click a plug-in to load it. Every parameter is a bar to drag, the plug-in's own editor
 * opens in a window of its own, an instrument is played with the keyboard at the bottom (by mouse,
 * or by the keys A W S E D ... after a click on it), and an effect is fed the chosen source.
 * <p>
 * A plug-in runs in this process, so it has to be built for the architecture of the jvm: the ones
 * that are not are greyed out. Use an x86_64 jvm for the intel only ones.
 * <p>
 * Three threads are at work: swing's, the audio thread, which only renders, and the AppKit main
 * thread, where everything else is asked of the plug-in, because that is where plug-ins expect
 * to be called when they have a gui.
 *
 * @author <a href="mailto:umjammer@gmail.com">Naohide Sano</a> (nsano)
 * @version 0.00 2026-12-24 nsano initial version <br>
 */
public class VstGuiSample {

    private static final Logger logger = getLogger(VstGuiSample.class.getName());

    private static final int SAMPLE_RATE = 44100;
    private static final int BLOCK_SIZE = 512;

    /** @param args [0] a plug-in to load at once, optional */
    public static void main(String[] args) {
        if (!System.getProperty("os.name").startsWith("Mac")) {
            System.err.println("this sample is for macOS only");
            return;
        }
        SwingUtilities.invokeLater(() -> {
            VstGuiSample app = new VstGuiSample();
            app.frame.setVisible(true);
            if (args.length > 0) app.load(new File(args[0]));
        });
    }

    // installed plug-ins

    /** @param archs what the binary is built for, in the spelling of {@code lipo} */
    record Installed(File file, Set<String> archs) {

        boolean isLoadable() {
            return archs.contains(System.getProperty("os.arch").equals("aarch64") ? "arm64" : "x86_64");
        }

        @Override public String toString() {
            return file.getName().replaceFirst("\\.vst$", "");
        }
    }

    static List<Installed> scan() {
        List<Installed> result = new ArrayList<>();
        for (Path dir : List.of(
                Path.of(System.getProperty("user.home"), "Library/Audio/Plug-Ins/VST"),
                Path.of("/Library/Audio/Plug-Ins/VST"))) {
            if (!Files.isDirectory(dir)) continue;
            try (Stream<Path> files = Files.walk(dir, 3)) { // vendors make folders of their own
                files.map(Path::toFile)
                        .filter(f -> f.isDirectory() && VstPlugin.isPluginFile(f))
                        .forEach(f -> result.add(new Installed(f, archsOf(f))));
            } catch (IOException | RuntimeException e) {
                logger.log(Level.WARNING, "cannot scan " + dir, e);
            }
        }
        result.sort(Comparator.comparing(Installed::toString, String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    /** reads the architectures out of the mach-o header */
    static Set<String> archsOf(File bundle) {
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

    // audio

    enum Source { ARPEGGIO, NOISE, SILENCE }

    private volatile Source source = Source.ARPEGGIO;
    private volatile float volume = 0.5f;
    /** the loudest sample since the meter looked last */
    private volatile float peak;
    private volatile long samplePosition;

    private class AudioThread extends Thread {

        final VstPlugin plugin;
        final SourceDataLine line;
        volatile boolean running = true;

        AudioThread(VstPlugin plugin) throws LineUnavailableException {
            super("vst audio");
            this.plugin = plugin;
            AudioFormat format = new AudioFormat(SAMPLE_RATE, 16, 2, true, false);
            line = AudioSystem.getSourceDataLine(format);
            line.open(format, BLOCK_SIZE * 4 * format.getFrameSize());
            setDaemon(true);
            setPriority(MAX_PRIORITY);
        }

        @Override public void run() {
            float[][] inputs = new float[plugin.getNumInputs()][BLOCK_SIZE];
            float[][] outputs = new float[plugin.getNumOutputs()][BLOCK_SIZE];
            byte[] pcm = new byte[BLOCK_SIZE * 4];
            line.start();
            try {
                while (running) {
                    if (inputs.length > 0) {
                        generate(inputs[0]);
                        for (int ch = 1; ch < inputs.length; ch++) {
                            // the rest are side chains
                            if (ch == 1) System.arraycopy(inputs[0], 0, inputs[1], 0, BLOCK_SIZE);
                        }
                    }
                    plugin.processReplacing(inputs, outputs, BLOCK_SIZE);
                    samplePosition += BLOCK_SIZE;
                    write(outputs, pcm);
                    line.write(pcm, 0, pcm.length);
                }
            } catch (Throwable t) {
                logger.log(Level.ERROR, "rendering failed", t);
                status("rendering failed: " + t);
            } finally {
                line.stop();
                line.close();
            }
        }

        private void write(float[][] outputs, byte[] pcm) {
            float max = peak;
            for (int ch = 0; ch < 2; ch++) {
                float[] out = outputs.length == 0 ? null : outputs[Math.min(ch, outputs.length - 1)];
                for (int i = 0; i < BLOCK_SIZE; i++) {
                    float v = out == null ? 0 : out[i] * volume;
                    max = Math.max(max, Math.abs(v));
                    int s = (int) (Math.clamp(v, -1f, 1f) * Short.MAX_VALUE);
                    pcm[i * 4 + ch * 2] = (byte) s;
                    pcm[i * 4 + ch * 2 + 1] = (byte) (s >> 8);
                }
            }
            peak = max;
        }

        private static final int[] NOTES = {45, 57, 60, 64, 69, 64, 60, 57};

        private double phase;

        /** what an effect gets to work on */
        private void generate(float[] buffer) {
            int step = SAMPLE_RATE / 4;
            for (int i = 0; i < buffer.length; i++) {
                long position = samplePosition + i;
                buffer[i] = switch (source) {
                    case SILENCE -> 0;
                    case NOISE -> (float) (Math.random() - 0.5) * 0.4f;
                    case ARPEGGIO -> {
                        int note = NOTES[(int) (position / step % NOTES.length)];
                        phase = (phase + 440 * Math.pow(2, (note - 69) / 12.0) / SAMPLE_RATE) % 1;
                        double t = (position % step) / (double) SAMPLE_RATE;
                        double envelope = Math.min(1, t * 500) * Math.exp(-t * 8);
                        yield (float) ((phase * 2 - 1) * envelope * 0.4);
                    }
                };
            }
        }

        void finish() {
            running = false;
            try {
                join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            // closing a plug-in that is still rendering would crash
            if (isAlive()) throw new IllegalStateException("the plug-in does not stop rendering");
        }
    }

    private class Host implements VstHost {

        @Override public float getSampleRate() { return SAMPLE_RATE; }
        @Override public int getBlockSize() { return BLOCK_SIZE; }
        @Override public long getSamplePosition() { return samplePosition; }
        @Override public String getProduct() { return "VstGuiSample"; }

        /** called by any thread, also the audio one */
        @Override public void automate(VstPlugin vst, int index, float value) {
            onMain(() -> {
                if (vst == null || vst != plugin) return;
                String display = displayOf(vst, index);
                SwingUtilities.invokeLater(() -> parameters.update(index, value, display));
            });
        }

        @Override public void updateDisplay(VstPlugin vst) {
            SwingUtilities.invokeLater(refresher::restart);
        }

        @Override public boolean sizeWindow(VstPlugin vst, int width, int height) {
            onMain(() -> {
                if (editor != null) editor.setSize(width, height);
            });
            return true;
        }
    }

    // the plug-in. fields and methods here belong to the main thread

    private VstPlugin plugin;
    private AudioThread audio;
    private Cocoa.Window editor;

    /** what swing gets to know about a plug-in, so that it needs not ask */
    private record Info(String title, boolean synth, boolean hasEditor, List<String> programs, int program) {}

    private record Parameters(String[] names, float[] values, String[] displays) {}

    private static void onMain(Runnable task) {
        Cocoa.runOnMainThread(task);
    }

    private static String displayOf(VstPlugin vst, int index) {
        return (vst.getParamDisplay(index) + " " + vst.getParamLabel(index)).trim();
    }

    private static Parameters parametersOf(VstPlugin vst) {
        int count = vst.getNumParams();
        Parameters p = new Parameters(new String[count], vst.getParameters(), new String[count]);
        for (int i = 0; i < count; i++) {
            p.names[i] = vst.getParamName(i);
            p.displays[i] = displayOf(vst, i);
        }
        return p;
    }

    private static Info infoOf(VstPlugin vst) {
        String name = vst.getName().isEmpty() ? vst.getFile().getName() : vst.getName();
        List<String> programs = new ArrayList<>();
        for (int i = 0; i < vst.getNumPrograms(); i++) {
            programs.add((i + 1) + ": " + vst.getProgramName(i));
        }
        String title = "%s / %s - %s, in: %d, out: %d, parameters: %d".formatted(
                name, vst.getVendorString(), vst.isSynth() ? "instrument" : "effect",
                vst.getNumInputs(), vst.getNumOutputs(), vst.getNumParams());
        return new Info(title, vst.isSynth(), vst.hasEditor(), programs, vst.getProgram());
    }

    private void openPlugin(File file) throws LineUnavailableException {
        closePlugin();
        VstPlugin vst = new VstPlugin(file, new Host());
        vst.open();
        try {
            vst.setSampleRate(SAMPLE_RATE);
            vst.setBlockSize(BLOCK_SIZE);
            vst.resume();
            samplePosition = 0;
            audio = new AudioThread(vst);
        } catch (Throwable t) {
            vst.close();
            throw t;
        }
        plugin = vst;
        audio.start();
    }

    private void closePlugin() {
        if (plugin == null) return;
        closeEditor();
        audio.finish();
        plugin.close();
        plugin = null;
        audio = null;
    }

    private void openEditor() {
        if (plugin == null) return;
        if (editor != null) {
            editor.toFront();
            return;
        }
        ERect rect = plugin.getEditRect();
        int width = rect == null ? 0 : rect.right - rect.left;
        int height = rect == null ? 0 : rect.bottom - rect.top;
        if (width <= 0 || height <= 0) {
            width = 640;
            height = 480;
        }
        editor = new Cocoa.Window(plugin.getName(), width, height);
        if (!plugin.editOpen(editor.getContentView())) {
            closeEditor();
            status("the plug-in does not open its editor");
            return;
        }
        // some know their size only now
        rect = plugin.getEditRect();
        if (rect != null && rect.right > rect.left && rect.bottom > rect.top) {
            editor.setSize(rect.right - rect.left, rect.bottom - rect.top);
        }
        editor.show();
    }

    private void closeEditor() {
        if (editor == null) return;
        plugin.editClose();
        editor.dispose();
        editor = null;
    }

    private void idleEditor() {
        if (editor == null) return;
        if (editor.isClosed()) {
            closeEditor();
        } else {
            plugin.editIdle();
        }
    }

    // the gui. everything from here on belongs to the swing thread

    final JFrame frame = new JFrame("VST");
    private final JList<Installed> list = new JList<>(scan().toArray(Installed[]::new));
    private final JLabel title = new JLabel("double-click a plug-in to load it");
    private final JLabel status = new JLabel(" ");
    private final JComboBox<String> programs = new JComboBox<>();
    private final JButton editorButton = new JButton("Editor");
    private final JButton unloadButton = new JButton("Unload");
    private final JComboBox<Source> sources = new JComboBox<>(Source.values());
    private final JProgressBar meter = new JProgressBar(0, 100);
    private final ParameterModel parameters = new ParameterModel();
    private final Piano piano = new Piano();

    private boolean loading;
    /** the programs are being filled in, not chosen */
    private boolean filling;

    /** a plug-in may say many times in a row that its display changed */
    private final Timer refresher = new Timer(200, e -> refresh());

    VstGuiSample() {
        refresher.setRepeats(false);

        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(
                    JList<?> list, Object value, int index, boolean selected, boolean focused) {
                super.getListCellRendererComponent(list, value, index, selected, focused);
                Installed installed = (Installed) value;
                setEnabled(installed.isLoadable());
                setToolTipText(installed.file + " " + installed.archs);
                if (!installed.isLoadable()) setText(installed + " " + installed.archs);
                return this;
            }
        });
        list.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2) loadSelected();
            }
        });
        list.addKeyListener(new KeyAdapter() {
            @Override public void keyPressed(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_ENTER) loadSelected();
            }
        });

        programs.setPrototypeDisplayValue("000: a program name");
        programs.addActionListener(e -> {
            int index = programs.getSelectedIndex();
            if (filling || index < 0) return;
            onMain(() -> {
                if (plugin != null) plugin.setProgram(index);
            });
            refresher.restart();
        });
        editorButton.addActionListener(e -> onMain(this::openEditor));
        unloadButton.addActionListener(e -> unload());
        sources.addActionListener(e -> source = (Source) sources.getSelectedItem());

        JSlider volumeSlider = new JSlider(0, 100, (int) (volume * 100));
        volumeSlider.setPreferredSize(new Dimension(120, volumeSlider.getPreferredSize().height));
        volumeSlider.addChangeListener(e -> volume = volumeSlider.getValue() / 100f);
        meter.setPreferredSize(new Dimension(120, meter.getPreferredSize().height));

        JTable table = new JTable(parameters);
        TableRowSorter<ParameterModel> sorter = new TableRowSorter<>(parameters);
        table.setRowSorter(sorter);
        table.setRowHeight(22);
        table.getColumnModel().getColumn(0).setMaxWidth(60);
        table.getColumnModel().getColumn(2).setPreferredWidth(300);
        Bar bar = new Bar();
        table.getColumnModel().getColumn(2).setCellRenderer((t, value, selected, focused, row, column) -> {
            bar.value = (Float) value;
            return bar;
        });
        MouseAdapter dragger = new MouseAdapter() {
            int row = -1;

            @Override public void mousePressed(MouseEvent e) {
                boolean onBar = SwingUtilities.isLeftMouseButton(e)
                        && table.convertColumnIndexToModel(table.columnAtPoint(e.getPoint())) == 2;
                row = onBar ? table.rowAtPoint(e.getPoint()) : -1;
                mouseDragged(e);
            }

            @Override public void mouseDragged(MouseEvent e) {
                if (row < 0 || row >= table.getRowCount()) return;
                var cell = table.getCellRect(row, table.convertColumnIndexToView(2), false);
                float value = Math.clamp((e.getX() - cell.x) / (float) cell.width, 0f, 1f);
                setParameter(table.convertRowIndexToModel(row), value);
            }

            @Override public void mouseReleased(MouseEvent e) {
                row = -1;
            }
        };
        table.addMouseListener(dragger);
        table.addMouseMotionListener(dragger);

        JTextField filter = new JTextField(12);
        filter.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { changedUpdate(e); }
            @Override public void removeUpdate(DocumentEvent e) { changedUpdate(e); }
            @Override public void changedUpdate(DocumentEvent e) {
                sorter.setRowFilter(RowFilter.regexFilter("(?i)" + Pattern.quote(filter.getText()), 1));
            }
        });

        JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEFT));
        controls.add(new JLabel("Program"));
        controls.add(programs);
        controls.add(editorButton);
        controls.add(unloadButton);
        controls.add(new JLabel("Find"));
        controls.add(filter);

        JPanel sound = new JPanel(new FlowLayout(FlowLayout.LEFT));
        sound.add(new JLabel("Effect input"));
        sound.add(sources);
        sound.add(new JLabel("Volume"));
        sound.add(volumeSlider);
        sound.add(meter);

        JPanel top = new JPanel(new BorderLayout());
        title.setBorder(BorderFactory.createEmptyBorder(8, 8, 0, 8));
        top.add(title, BorderLayout.NORTH);
        top.add(controls, BorderLayout.CENTER);
        top.add(sound, BorderLayout.SOUTH);

        JPanel right = new JPanel(new BorderLayout());
        right.add(top, BorderLayout.NORTH);
        right.add(new JScrollPane(table), BorderLayout.CENTER);
        right.add(piano, BorderLayout.SOUTH);

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, new JScrollPane(list), right);
        split.setDividerLocation(240);
        status.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
        frame.add(split, BorderLayout.CENTER);
        frame.add(status, BorderLayout.SOUTH);
        frame.setSize(1000, 680);
        frame.setLocationByPlatform(true);
        frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) {
                quit();
            }
        });

        AtomicBoolean idling = new AtomicBoolean();
        new Timer(40, e -> {
            meter.setValue((int) (peak * 100));
            peak = 0;
            // not to pile up while the main thread is busy
            if (idling.compareAndSet(false, true)) {
                onMain(() -> {
                    try {
                        idleEditor();
                    } finally {
                        idling.set(false);
                    }
                });
            }
        }).start();

        show(null, null);
    }

    private void status(String message) {
        SwingUtilities.invokeLater(() -> status.setText(message));
    }

    private void loadSelected() {
        Installed installed = list.getSelectedValue();
        if (installed == null) return;
        if (!installed.isLoadable()) {
            status.setText(installed + " is built for " + installed.archs + ", this jvm is "
                    + System.getProperty("os.arch"));
            return;
        }
        load(installed.file);
    }

    void load(File file) {
        if (loading) return;
        loading = true;
        show(null, null);
        title.setText("loading " + file.getName() + " ...");
        status.setText(" ");
        onMain(() -> {
            Info info = null;
            Parameters params = null;
            try {
                openPlugin(file);
                info = infoOf(plugin);
                params = parametersOf(plugin);
            } catch (Throwable t) {
                logger.log(Level.ERROR, "cannot load " + file, t);
                status("cannot load " + file.getName() + ": " + t.getMessage());
            }
            Info i = info;
            Parameters p = params;
            SwingUtilities.invokeLater(() -> {
                loading = false;
                show(i, p);
            });
        });
    }

    private void unload() {
        show(null, null);
        onMain(this::closePlugin);
    }

    /** reads everything again, after a program change for one */
    private void refresh() {
        onMain(() -> {
            if (plugin == null) return;
            Info info = infoOf(plugin);
            Parameters params = parametersOf(plugin);
            SwingUtilities.invokeLater(() -> {
                if (!loading && unloadButton.isEnabled()) show(info, params);
            });
        });
    }

    /** @param info null when nothing is loaded */
    private void show(Info info, Parameters params) {
        boolean loaded = info != null;
        title.setText(loaded ? info.title : "double-click a plug-in to load it");
        filling = true;
        programs.removeAllItems();
        if (loaded) {
            info.programs.forEach(programs::addItem);
            if (info.program >= 0 && info.program < info.programs.size()) programs.setSelectedIndex(info.program);
        }
        filling = false;
        programs.setEnabled(loaded && info.programs.size() > 1);
        editorButton.setEnabled(loaded && info.hasEditor);
        unloadButton.setEnabled(loaded);
        sources.setEnabled(loaded && !info.synth);
        piano.setEnabled(loaded && info.synth);
        piano.repaint();
        parameters.set(params);
    }

    private void setParameter(int index, float value) {
        parameters.update(index, value, null);
        onMain(() -> {
            if (plugin == null || index >= plugin.getNumParams()) return;
            plugin.setParameter(index, value);
            String display = displayOf(plugin, index);
            SwingUtilities.invokeLater(() -> parameters.update(index, null, display));
        });
    }

    private void note(int note, boolean on) {
        byte[] message = {(byte) (on ? 0x90 : 0x80), (byte) note, (byte) (on ? 100 : 0)};
        onMain(() -> {
            if (plugin != null) plugin.getEventQueue().add(message, 0);
        });
    }

    private void quit() {
        frame.setVisible(false);
        CountDownLatch closed = new CountDownLatch(1);
        onMain(() -> {
            try {
                closePlugin();
            } finally {
                closed.countDown();
            }
        });
        new Thread(() -> {
            try {
                if (!closed.await(5, TimeUnit.SECONDS)) logger.log(Level.WARNING, "the plug-in does not close");
            } catch (InterruptedException ignored) {
            }
            System.exit(0);
        }, "quit").start();
    }

    /** a table rather than sliders, because there are plug-ins with thousands of parameters */
    private static class ParameterModel extends AbstractTableModel {

        private static final String[] COLUMNS = {"#", "Name", "Value", "Display"};
        private static final Parameters NONE = new Parameters(new String[0], new float[0], new String[0]);

        private Parameters p = NONE;

        /** keeps the table's scroll position and selection when only the values are new */
        void set(Parameters parameters) {
            Parameters old = p;
            p = parameters == null ? NONE : parameters;
            if (p.names.length > 0 && Arrays.equals(old.names, p.names)) {
                fireTableRowsUpdated(0, p.names.length - 1);
            } else {
                fireTableDataChanged();
            }
        }

        /** null leaves a value as it is */
        void update(int index, Float value, String display) {
            if (index < 0 || index >= p.names.length) return;
            if (value != null) p.values[index] = value;
            if (display != null) p.displays[index] = display;
            fireTableRowsUpdated(index, index);
        }

        @Override public int getRowCount() { return p.names.length; }
        @Override public int getColumnCount() { return COLUMNS.length; }
        @Override public String getColumnName(int column) { return COLUMNS[column]; }

        @Override public Class<?> getColumnClass(int column) {
            return switch (column) {
                case 0 -> Integer.class;
                case 2 -> Float.class;
                default -> String.class;
            };
        }

        @Override public Object getValueAt(int row, int column) {
            return switch (column) {
                case 0 -> row;
                case 1 -> p.names[row];
                case 2 -> p.values[row];
                default -> p.displays[row];
            };
        }
    }

    /** one parameter's value from 0 to 1 */
    private static class Bar extends JComponent {

        float value;

        @Override protected void paintComponent(Graphics g) {
            int width = getWidth(), height = getHeight();
            g.setColor(new Color(0xdddddd));
            g.fillRect(0, 3, width, height - 6);
            g.setColor(new Color(0x4a90d9));
            g.fillRect(0, 3, Math.round(width * Math.clamp(value, 0f, 1f)), height - 6);
        }
    }

    /** four octaves to play an instrument with */
    private class Piano extends JComponent {

        private static final int LOWEST = 36;
        private static final int OCTAVES = 4;
        private static final int WHITES = OCTAVES * 7 + 1;
        private static final int[] WHITE_NOTES = {0, 2, 4, 5, 7, 9, 11};
        /** from the middle c up, laid out as on a piano */
        private static final String KEYS = "AWSEDFTGYHUJKOLP";

        private final Set<Integer> sounding = new TreeSet<>();
        private int mouseNote = -1;

        Piano() {
            setPreferredSize(new Dimension(600, 90));
            setFocusable(true);
            MouseAdapter mouse = new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) {
                    requestFocusInWindow();
                    move(isEnabled() ? noteAt(e.getX(), e.getY()) : -1);
                }
                @Override public void mouseDragged(MouseEvent e) {
                    move(isEnabled() ? noteAt(e.getX(), e.getY()) : -1);
                }
                @Override public void mouseReleased(MouseEvent e) {
                    move(-1);
                }
                private void move(int note) {
                    if (note == mouseNote) return;
                    if (mouseNote >= 0) off(mouseNote);
                    mouseNote = note;
                    if (note >= 0) on(note);
                }
            };
            addMouseListener(mouse);
            addMouseMotionListener(mouse);
            addKeyListener(new KeyAdapter() {
                @Override public void keyPressed(KeyEvent e) {
                    int key = KEYS.indexOf(e.getKeyCode());
                    if (key >= 0 && isEnabled() && !e.isMetaDown()) on(60 + key);
                }
                @Override public void keyReleased(KeyEvent e) {
                    int key = KEYS.indexOf(e.getKeyCode());
                    if (key >= 0) off(60 + key);
                }
            });
            addFocusListener(new FocusAdapter() {
                @Override public void focusLost(FocusEvent e) { // the key releases go elsewhere
                    List.copyOf(sounding).forEach(Piano.this::off);
                    mouseNote = -1;
                }
            });
        }

        private void on(int note) {
            if (!sounding.add(note)) return; // key repeat
            note(note, true);
            repaint();
        }

        private void off(int note) {
            if (!sounding.remove(note)) return;
            note(note, false);
            repaint();
        }

        private void note(int note, boolean on) {
            VstGuiSample.this.note(note, on);
        }

        private int white(int index) {
            return LOWEST + index / 7 * 12 + WHITE_NOTES[index % 7];
        }

        /** whether a black key sits at the right edge of a white one */
        private boolean hasSharp(int index) {
            return index < WHITES - 1 && white(index + 1) - white(index) == 2;
        }

        private int noteAt(int x, int y) {
            double width = getWidth() / (double) WHITES;
            if (x < 0 || x >= getWidth() || y < 0 || y >= getHeight()) return -1;
            if (y < getHeight() * 0.6) {
                int edge = (int) Math.round(x / width);
                if (edge > 0 && hasSharp(edge - 1) && Math.abs(x - edge * width) < width * 0.3) {
                    return white(edge - 1) + 1;
                }
            }
            return white((int) (x / width));
        }

        @Override protected void paintComponent(Graphics g) {
            double width = getWidth() / (double) WHITES;
            int height = getHeight();
            Color pressed = new Color(0x4a90d9);
            for (int i = 0; i < WHITES; i++) {
                int x = (int) (i * width);
                int w = (int) ((i + 1) * width) - x;
                g.setColor(sounding.contains(white(i)) ? pressed : isEnabled() ? Color.white : Color.lightGray);
                g.fillRect(x, 0, w, height);
                g.setColor(Color.gray);
                g.drawRect(x, 0, w, height - 1);
            }
            for (int i = 0; i < WHITES; i++) {
                if (!hasSharp(i)) continue;
                g.setColor(sounding.contains(white(i) + 1) ? pressed : isEnabled() ? Color.black : Color.gray);
                g.fillRect((int) ((i + 1 - 0.3) * width), 0, (int) (width * 0.6), (int) (height * 0.6));
            }
        }
    }
}
