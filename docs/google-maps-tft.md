# Google Maps on the CFMOTO 450NK dash: preparation

**Status: not authorized, not implemented, disabled.** Checked on 27 December 2026.

No verified written authorization from Google is on file. This branch contains no Google Maps SDK, no
API key and no code that obtains, captures or sends a Google map. Whether Google Maps works on the TFT
is **not verified**, neither legally nor technically.

## 1. Architecture

```
RideService (position, route, trips)
      |
      v  MapState
DashMap  <-- the only place where a map provider plugs in
  |- MapRenderer: our map (Mapsforge / OpenStreetMap)      in use
  |- Google provider                                       does not exist
      |
      v  finished picture (Canvas)
DashVideo (H.264 encoder)
      |
      v  video frames
DashServer (Wi-Fi link) --> TFT dash
```

- A provider receives plain data (`MapState`) and draws a picture. It knows nothing about video or Wi-Fi.
- `DashVideo` and `DashServer` know nothing about maps. They are not changed on this branch.
- `DashMaps.choose` decides which provider is used. Google needs the flag **and** an implementation.
  With either one missing, our own map is used.

### The flag

`GOOGLE_MAPS_TFT_AUTHORIZED` in `app/build.gradle.kts` is `false`. It is fixed when the app is built, so no
setting in the app can change it. Setting it to `true` today changes nothing, because there is no
implementation. A unit test fails if either the flag or the list of implementations changes by accident.

## 2. Files

Changed on this branch:

| File | Change |
| --- | --- |
| `map/DashMap.kt` | New: provider interface and the selection rule |
| `map/MapRenderer.kt` | Implements the interface. Drawing is unchanged |
| `ride/RideService.kt` | Holds a `DashMap` instead of a `MapRenderer`, and logs the choice |
| `app/build.gradle.kts` | The flag |
| `app/src/test/.../RecordsTest.kt` | Tests for the selection rule |
| `.github/workflows/build.yml` | Builds `feature/**` and publishes to separate result branches |

To be changed only after authorization:

| File | Change |
| --- | --- |
| New Google provider in `map/` | Implements `DashMap` in the way Google approves |
| `map/DashMap.kt`, `app/build.gradle.kts` | Add the implementation, the SDK and the flag |
| `AndroidManifest.xml`, `build.yml` | API key from a GitHub secret, never from source code |
| `MainActivity.kt` | Map choice in Setup, terms and privacy links |

Not to be changed: `DashVideo.kt`, `DashServer.kt`, `Handshake.kt`, `PxcFrame.kt`, `Handlebar.kt`, `BikeDetector.kt`,
`TripRecorder.kt`, `Navigator.kt`.

## 3. Technical requirements

What any provider has to deliver, measured against how our own map works today:

| Step | Requirement | Today |
| --- | --- | --- |
| Rendering | Any size the dash asks for, with the phone locked and no window on screen | Our map draws to a plain bitmap |
| Speed | A finished picture about every 100 ms | 10 pictures a second |
| Threading | Drawing happens on the video thread, not the main thread | Our map allows this |
| Frame capture | None for our own map: it draws straight into the picture | Not needed |
| Encoding | H.264 baseline, about 2.5 Mbit/s, one keyframe a second | `DashVideo` |
| Transmission | One frame per request from the dash, which gives up after about 9 seconds | `DashServer` |

**Open point:** how a Google picture would be obtained for the encoder is deliberately not specified. The method
is part of what Google has to approve, and choosing it first could mean designing around the restrictions.
Whether the SDK can draw with the phone locked is unknown and has not been tested.

## 4. Google restrictions that prevent this today

Google Maps Platform Terms of Service, <https://cloud.google.com/maps-platform/terms>. This is our reading, not legal advice.

| Section | Subject | Effect |
| --- | --- | --- |
| 3.2.3(f) | No use in connection with an app or device embedded in a vehicle | Main blocker: the TFT is built into the motorcycle |
| 3.2.3(a) | No exporting or resharing of Google Maps content outside the services | Sending rendered frames to the dash may count as this |
| 3.2.3(e) | No use with or near a non-Google map | Offering both maps in one app, or our route on Google's map, is unclear |
| 3.2.3(d) | No re-creating Google Maps features | Turn-by-turn on Google's map is unclear |
| 3.2.2(b) | Attribution has to stay visible | Google's logo and notices must be readable on the TFT |
| 18.12 | Amendments must be in writing and signed by both parties | Defines what a valid exception looks like |

Other Google products:

- **Navigation SDK:** Google's policy page allows it only for commercial applications, so not for this personal app.
- **Navigation Connect API:** for business tracking of drivers, not a map display. Not suitable.
- **Android Auto:** the way Google documents for vehicle screens. Not part of this branch.

## 5. What needs Google's written authorization

1. Showing any Google Maps content on the TFT.
2. The method used to obtain the rendered picture.
3. Encoding that picture and sending it to the dash over Wi-Fi.
4. Offering Google Maps and OpenStreetMap as choices in the same app.
5. Drawing our own route and turn panel over Google's map.
6. Doing all of this as a personal, noncommercial app with a billing address in the Philippines.

Not needing it: our own map, the video encoder, the dash link, handlebar buttons and trip recording.

### What counts as authorization

- A signed amendment, or a clear written statement from Google that this use is allowed.
- It must come from a Google address or a real support case, and answer the points above.
- Save it privately. Do not commit it, because this repository is public.

## 6. Dependencies

| Dependency | Version | On this branch |
| --- | --- | --- |
| Mapsforge | 0.25.0 | Yes |
| AndroidX Core, Activity | 1.18.0, 1.13.0 | Yes |
| Google code scanner (reads the dash QR code) | 16.1.0 | Yes |
| Maps SDK for Android (`play-services-maps`) | 20.1.0, needs Android 6 (API 23) or later | **No**, only after authorization |

## 7. Google Maps SDK integration requirements

Only after authorization:

1. A Google Cloud project with billing turned on, and Maps SDK for Android enabled.
2. An API key limited to Maps SDK for Android, the package `com.nk450.companion` and the SHA-1 of a **new, private**
   signing key. The old test key is in the public history and must not be used for this.
3. The API key stored as a GitHub secret and placed in the manifest while building.
4. Terms of service and privacy policy links in the app, as section 3.2.2(a) requires.

## 8. TFT compatibility

| Item | State |
| --- | --- |
| Dash shows video sent by this app | Confirmed by the owner with version 0.2.0 on a 2024 450NK |
| Dash shows video with the phone locked for 10 minutes | Not yet confirmed |
| Handlebar buttons with this app | Not yet tested on the motorcycle |
| **Google Maps on the TFT** | **Not verified. Do not claim compatibility** |

## 9. Order of work after authorization

1. Check the authorization and its conditions, and record the date and scope here.
2. Test on the phone only whether the approved method can meet section 3.
3. Implement the provider, then turn on the flag in the same reviewed change.
4. Test parked with the dash, then 10 minutes locked, then on a short familiar route.
5. Update section 8 with real results only.
