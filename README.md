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

### VST 3

[Vst3Module](src/main/java/vavi/sound/vst3/Vst3Module.java) opens a `.vst3` bundle and
[Vst3Plugin](src/main/java/vavi/sound/vst3/Vst3Plugin.java) hosts a plug-in in it. macOS only so far.

## References

- [vavi-sound-mdplayer](https://github.com/umjammer/vavi-sound-mdplayer)
- [vavi-sound-amame](https://github.com/umjammer/vavi-sound-amame)

## TODO

---

<sub>image designed by @umjammer, drawn by nano banana</sub>
