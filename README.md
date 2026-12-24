[![Release](https://jitpack.io/v/umjammer/vavi-sound-vst.svg)](https://jitpack.io/#umjammer/vavi-sound-vst)
[![Java CI](https://github.com/umjammer/vavi-sound-vst/actions/workflows/maven.yml/badge.svg)](https://github.com/umjammer/vavi-sound-vst/actions/workflows/maven.yml)
[![CodeQL](https://github.com/umjammer/vavi-sound-vst/actions/workflows/codeql.yml/badge.svg)](https://github.com/umjammer/vavi-sound-vst/actions/workflows/codeql.yml)
![Java](https://img.shields.io/badge/Java-25-b07219)

# vavi-sound-vst

<img alt="logo" src="src/test/resources/duke_vst.png" width="160" />

vst via jna

## Install

 * [maven](https://jitpack.io/#umjammer/vavi-sound-vst)

## Usage

### GUI sample (macOS)

[VstGuiSample](src/test/java/vavi/sound/vst/VstGuiSample.java) lists the VST 2 and VST 3 plug-ins in
`/Library/Audio/Plug-Ins` and `~/Library/Audio/Plug-Ins`, plays them, and controls their parameters, programs and own editors.

```shell
$ mvn test-compile exec:exec -Dexec.classpathScope=test -Dexec.executable=java \
    -Dexec.args="--enable-native-access=ALL-UNNAMED -cp %classpath vavi.sound.vst.VstGuiSample"
```

A plug-in has to be built for the architecture of the JVM. For the Intel only ones on Apple silicon,
give the `java` of an x86_64 JDK as `exec.executable`.

### java sound: VST effects on any output

[VstSourceDataLine](src/main/java/vavi/sound/sampled/vst/VstSourceDataLine.java) is a `SourceDataLine` that plays through
a chain of VST 2 / VST 3 effects. It is published by a mixer provider as `VST Mixer`, so a player needs no change:

```java
System.setProperty("javax.sound.sampled.SourceDataLine", "#VST Mixer");
System.setProperty("vavi.sound.sampled.vst.VstSourceDataLine.effects", "Surge XT Effects,Reverb?Amount=0.2");
Synthesizer synthesizer = MidiSystem.getSynthesizer(); // "#Gervill"
synthesizer.open();
```

or by hand:

```java
VstSourceDataLine line = new VstSourceDataLine();
line.setEffects("Reverb.vst3");
line.open(new AudioFormat(44100, 16, 2, true, false));
HostedPlugin reverb = line.getEffects().getFirst();
Cocoa.runOnMainThread(() -> reverb.setParameter(1, 0.2f)); // plug-ins are to be used on the main thread
new SoftSynthesizer().open(line, null);
```

An effect is `plugin[#name][?parameter=value;parameter=value]`: the file name of an installed plug-in or a path, which
plug-in of a VST 3 module that has many, and parameters by name or index with values from 0 to 1. `,` separates effects.

The result is played by the first mixer of the JDK that is able to,
or the one named by `vavi.sound.sampled.vst.VstSourceDataLine.mixer`.

### VST 3

[Vst3Module](src/main/java/vavi/sound/vst3/Vst3Module.java) opens a `.vst3` bundle and
[Vst3Plugin](src/main/java/vavi/sound/vst3/Vst3Plugin.java) hosts a plug-in in it. macOS only so far.

## References

- [vavi-sound-mdplayer](https://github.com/umjammer/vavi-sound-mdplayer)
- [vavi-sound-amame](https://github.com/umjammer/vavi-sound-amame)

## TODO

---

<sub>image designed by @umjammer, drawn by nano banana</sub>
