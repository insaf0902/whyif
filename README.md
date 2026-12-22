# Whyif

**Use it online:** https://insaf0902.github.io/whyif/

GIF <-> MP4 converter. One page (`web/index.html`) is both the website and the Android app's UI.

- `web/index.html`: the whole web app. Host it anywhere over **https** (Chrome only offers the
  small-file H.264 encoder on https, localhost or a local file).
- Android app (7.0+): download `Whyif.apk` from this repository's Releases page.
- `android/`: Android project. Open in Android Studio, or run `gradle assembleRelease`.
  The build copies `web/index.html` in, so edit only that file.

Release builds are signed with a private key that is not in this repository. To sign, put your
keystore in `android/` and create `android/keystore.properties` with `storeFile`, `alias` and
`password`. Updates only install over the old app when signed with the same key.
Raise `versionCode` in `android/app/build.gradle` for each release.
