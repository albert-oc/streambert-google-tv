# Streambert TV (Google TV / Android TV MVP)

Native Android TV port of [Streambert](https://github.com/truelockmc/streambert) for sideload on Google TV sticks.

GPL-3.0. Based on upstream Streambert by truelockmc.

## What this MVP includes

- Leanback launcher entry (shows in Google TV apps row)
- Home: trending / top rated (TMDB)
- Search
- Detail + seasons/episodes
- Library (My list) + continue watching history
- Settings: TMDB token, language (EN/ES), source, subtitle lang, anime sub/dub
- Playback via fullscreen WebView embeds (same providers as desktop: VidSrc, Vidfast, Vidlove, Aether, Vidrift, Vidnest, Frembed)
- HiAnime (anime, sub/dub), resolved like desktop: the app scrapes the stream, then plays it with hls.js through an in-app proxy that sends the embed site's Referer. It is the default source for anime; when HiAnime lacks an episode the player switches to the next source and remembers that per episode. Skip intro uses AniSkip timings when available.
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

On first launch, open **Settings** and enter your TMDB Read Access Token (JWT). Two easier options than typing with the remote:

- Scan the QR code shown in Settings with a phone on the same Wi-Fi, paste the token on that page and send it.
- Use the Google TV app on your phone as a keyboard and paste the token into the field.

## Player controls

| Remote | Action |
| --- | --- |
| OK | Play / pause (plays the next episode now during the countdown) |
| Left / Right | Seek 10 s; holding speeds up to 20 s and 30 s steps |
| Up | Controls: subtitles & audio, skip intro, start over, next episode, source, cursor |
| Down | Subtitles & audio menu |
| Back | Close menus; cancel the next-episode countdown; press twice to exit |

Playback starts automatically, resumes where you left off, and the next episode starts after a 10 s countdown. The cursor button gives a pointer for the provider's own buttons.

## Notes

- Desktop Streambert plays most sources inside Electron webviews; this MVP mirrors that with Android WebView so movies/TV stream on-device quickly.
- The web player is the only playback engine. The app draws its own controls and drives the video inside the embed page; subtitle and audio lists depend on what each provider exposes.
