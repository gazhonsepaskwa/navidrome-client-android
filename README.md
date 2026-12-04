# Egg Player

Egg Player is a native Android music client for Navidrome. It uses Kotlin, Jetpack Compose, and AndroidX Media3, with an artwork-led interface built around Home, Search, Library, and a persistent mini-player.

- Browse albums, artists, and playlists directly in **Library**. Filter by type, search the catalog, and manage favorites and playlists.
- Stream music with quality settings, listen in the background, and control playback from the lock screen, a headset, or Android Auto.
- Download tracks, albums, or playlists. Completed downloads are available from **Library → Downloads**, with an option to restrict downloads to unmetered networks.
- Egg Player saves your Navidrome catalog for offline browsing and search, and refreshes it when you reconnect. **Settings → Offline library** shows the last sync and lets you refresh it manually. Only tracks with completed audio downloads can play offline.
- Open the **Podcasts** tab to follow RSS feeds or browse a Navidrome library named Podcasts and albums tagged Podcast. Egg Player saves episode progress and supports episode downloads. Turn off **Show podcasts** in **Settings** to hide the podcast features and stop episode notifications while keeping your podcast data.
- Use **Podcasts → Link a YouTube channel** to follow public uploads as audio episodes. A channel ID, a `/channel/…` URL, or a channel feed URL works without a key. Looking up an `@handle` uses a YouTube Data API key entered in the app. The creator’s audio RSS feed is optional and adds its episodes to the same show. Egg Player excludes Shorts and plays uploads through the standard podcast player.
- Egg Player looks up audio streams through an Invidious resolver and plays them on demand. Change the service in **Settings → YouTube audio resolver**. The default resolver is `https://yt.chocolatemoo53.com`; it receives the video ID and returns a YouTube audio URL.
- Egg Player checks followed feeds for new episodes in the background. **Settings → New podcast episodes** controls notifications. Android determines when background checks run.
- **Home → Podcasts** shows the latest unfinished episode from each followed show below Library mix. Swipe between shows and use the cards to start or resume an episode.
- Artist pages fetch concert dates and release listings from MusicBrainz, and headlines from Google News.
- Edit your server connection and switch among Midnight, Daylight, Material You, and E‑ink in Settings. Material You uses wallpaper colors on Android 12 and later. E‑ink uses black and white controls, grayscale artwork, and less frequent playback updates.

## Listening stats and playback

The **Listening stats** card on **Home** opens albums ranked by Navidrome and the albums you last played. **Analyze server library** reads the play counts for tracks available to your account and ranks tracks and artists. Open **Recently played → Track history** from Home for tracks played on this phone.

Start a mix from an artist or genre page, or choose **Start track radio** from a track’s options. Egg Player uses server recommendations when available and falls back to genre or library tracks. Turn on **Autoplay** in Settings to continue after the queue ends. **Now playing** includes playback speed and a sleep timer that works while the app is in the background.

Drag the handle at the end of a queue row to move the track. The queue scrolls when you drag near either edge. Use **Now playing → Pitch** to transpose playback up or down by as many as 12 semitones. Pitch and speed settings are independent.

Navidrome syncs favorites, ratings, playlists, play counts, music queues and their playback position, and bookmarks for Navidrome episodes. External podcast subscriptions and positions, mixed queues with external episodes, search and detailed local track history, downloads, app settings, notification settings, and queue shuffle and repeat modes are stored on the device.

## Build and install

Use JDK 17 or later, the Android SDK Platform 36 and Platform Tools, and an internet connection for Gradle and Maven dependencies. Android Studio can set up the SDK and import this folder as a Gradle project. For a command-line build, set `JAVA_HOME` and `ANDROID_HOME`.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
adb devices
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The app runs on Android 8.0 and later. For USB installation, enable USB debugging on the phone and accept the phone’s authorization prompt. If ADB lists multiple devices, add `-s DEVICE_SERIAL` before `install`. On first launch, use the **Server URL**, **Username**, and **Password** fields to connect. A server address without a scheme defaults to HTTPS. A reverse proxy path prefix can be included in the URL.

## Local fixture

Run `python3 tools/demo_server.py` and connect using `http://10.0.2.2:8765` on the standard Android emulator, or run `adb reverse tcp:8765 tcp:8765` and connect using `http://127.0.0.1:8765` on a USB-connected phone. The fixture username is `demo` and its password is `eggplayer`. The fixture serves generated audio and artwork. Playlist and favorite changes reset when the server restarts.

Check that a track keeps playing after locking the phone, followed by a download that plays in airplane mode after restarting the app. For Android Auto, use the Desktop Head Unit or an Android Auto host that permits sideloaded media apps. Android Auto can browse the library and downloads and uses the same Media3 playback session as the phone.

## References

- [Spotify’s mobile Library](https://newsroom.spotify.com/2021-04-29/listeners-can-explore-their-spotify-collections-faster-and-easier-with-a-new-your-library-2/)
- [Spotify’s Now Playing controls](https://support.spotify.com/uk/article/now-playing/)
- [Navidrome’s Subsonic API compatibility](https://www.navidrome.org/docs/developers/subsonic-api/)
- [Android’s background playback and media library APIs](https://developer.android.com/media/media3/session/background-playback)
- [Android Auto support for media apps](https://developer.android.com/media/implement/surfaces/cars)
