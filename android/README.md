# Streambert TV (Google TV / Android TV MVP)

Native Android TV port of [Streambert](https://github.com/truelockmc/streambert) for sideload on Google TV sticks.

GPL-3.0. Based on upstream Streambert by truelockmc.

## What this MVP includes

- Leanback launcher entry (shows in Google TV apps row)
- Home: trending / top rated (TMDB)
- Search
- Detail + seasons/episodes
- Library (My list) + continue watching history
- Settings: TMDB token, language (EN/ES), source, subtitle lang, anime sub/dub, quality preference
- Playback via fullscreen WebView embeds (same providers as desktop: VidSrc, Vidfast, Vidlove, Aether, Vidrift, Vidnest, Frembed)
- Anime detection → AniList id when possible → Vidnest anime route

## Build

```bash
export JAVA_HOME="$HOME/Android/jdk/Contents/Home"
export ANDROID_HOME="$HOME/Android/sdk"
cd android
./gradlew :app:assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk`

## Install on stick

```bash
adb connect <tv-ip>:5555
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

On first launch, open **Settings** and paste your TMDB Read Access Token (JWT).

## Notes

- Desktop Streambert plays most sources inside Electron webviews; this MVP mirrors that with Android WebView so movies/TV stream on-device quickly.
- Native ExoPlayer + HiAnime HLS resolver is planned next for a more TV-native player/quality picker.
