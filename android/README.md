# MotoMaps for Android

The riding app: it follows a ride you planned on the MotoMaps website, with no
signal needed on the road.

## What this first version does

- **Your rides:** sign in with the same Google account as the website to get your
  saved rides, or open a GPX file from Export GPX.
- **Get ready for offline:** on wifi, the app asks the same route server as the
  website for turn-by-turn directions and saves them on the phone. It checks they
  follow your planned line. If they don't, it follows your line without spoken
  turns instead of taking you somewhere else. It also saves the map.
- **Offline map:** Mapbox Streets, the same look as the website: a low-detail map
  of all of New Zealand, plus full detail in a 2.5 km band either side of each
  ride you get ready.
- **Riding:** your position on the map, the next turn and how far to it, spoken
  prompts, speed in km/h, distance and time to go, the next stop, the day of a
  multi-day ride, and a warning that points you back when you leave the route.
  It never changes the plan on its own.
- **Simulate ride:** a pretend bike rides the route, so you can try it all on a
  laptop. Speed it up 4× or 10×, or tap Leave route to see the off-route warning.
  Test builds only: the finished (release) app has no Simulate ride button.

Coming next: recording what you ride (speed, elevation, time) into Completed
rides, Skip this waypoint, and rerouting without signal.

## Getting a test build

Every change under `android/` builds automatically. The installable file,
`MotoMaps-test.apk`, is on the
[android-test release](https://github.com/philtrimmer-dot/motomaps/releases/tag/android-test).

### Trying it on a Windows laptop (Android Studio emulator)

1. Install **Android Studio** from https://developer.android.com/studio (free) and
   open it once so it finishes setting up.
2. In Android Studio, open **Device Manager** (the phone icon on the right) and
   create a virtual device: pick **Pixel 8**, then a system image whose name
   includes **Google Play** (needed for Google sign-in), and finish.
3. Press ▶ next to the new device. A phone appears in a window.
4. Download `MotoMaps-test.apk` from the release page and **drag it onto the
   phone window**. It installs in a few seconds; MotoMaps appears in the app list.
5. In MotoMaps, sign in or open a GPX file, open a ride, tap **Get ready for
   offline**, then **Simulate ride**. Allow location when asked.

Tip: you can also play a GPX file as the emulator's GPS from the emulator's
**⋯ (Extended controls) › Location › Routes** and use **Start riding** instead.

## Setup still needed for Google sign-in

The website's Firebase project has to know about the Android app once:
Firebase console › Project settings › **Add app** › Android, with

- Package name: `nz.motomaps.app`
- SHA-1: `B5:40:B4:AF:5B:D8:B2:ED:36:6B:6B:2E:FC:C8:60:E6:F8:09:AA:EF`
  (the test signing key in `app/motomaps-test.jks`)

## For developers

Kotlin and Jetpack Compose, the Mapbox Maps SDK v11 for the map (offline via
TileStore regions, see `data/MapOffline.kt`), Firebase Auth and Firestore for rides
(`users/{uid}/rides/{id}`, field `json`, as written by the website). The Mapbox
public token comes from the `MAPBOX_TOKEN` environment variable (the GitHub
repository secret of that name in CI) or `mapboxToken` in your own
`~/.gradle/gradle.properties`. It has no URL restriction because phone apps send
no web address.

```
cd android
./gradlew testDebugUnitTest   # route-following tests
./gradlew assembleDebug       # app/build/outputs/apk/debug/app-debug.apk
```

The test key is committed on purpose so each test build installs over the last.
Publishing on the Play Store will need a separate private key.
