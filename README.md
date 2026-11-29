# SwamiPods

An Android app that shows battery, case status and listening mode (Noise Control) for your
AirPods, with its own UI: ring-style battery gauges, a dark hero card and a restyled case-open popup.

SwamiPods is a modified fork of [CAPod](https://github.com/d4rken-org/capod) by d4rken-org.
All Bluetooth/AAP protocol work comes from CAPod. See [NOTICE.md](NOTICE.md).

## Build

Requires JDK 17 and the Android SDK (Android Studio sets both up).

```
./gradlew :app:assembleFossDebug
```

The APK is written to `app/build/outputs/apk/foss/debug/`.

You can also let GitHub build it: push this project to a repository, then open
Actions > "Build debug APK" > Run workflow, and download the `swamipods-foss-debug-apk` artifact.

## License

GPL-3.0, same as CAPod. See [LICENSE](LICENSE). If you give the APK to anyone, they are entitled
to the source code of exactly that version (this repository is enough).
