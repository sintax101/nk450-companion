# NK450 Companion

Unofficial Android companion app for the CFMoto 450NK (2024, no T-Box), tested against a Galaxy S25 Ultra.

**Stage: turn-by-turn navigation.** It draws its own map, encodes it and sends it to the MotoPlay
dash without Android Auto and without keeping the phone screen on.

| Feature | Status |
| --- | --- |
| Map drawing without a screen | Implemented but not hardware-verified |
| Dash connection | Implemented and seen working on a 2024 450NK |
| Live position | Implemented but not hardware-verified |
| Zoom by speed and by distance to the destination | Implemented but not hardware-verified |
| Place search (OpenStreetMap, Photon) | Implemented |
| Screen-off test report | Implemented, logic covered by unit tests |
| Turn-by-turn and rerouting (Valhalla, OpenStreetMap) | Implemented but not hardware-verified |
| Places shared from Google Maps and other apps | Implemented but not hardware-verified |
| Voice | Left out on purpose |
| Live traffic | Not started |
| Handlebar controls | Not started, waiting for button test results |
| RPM, gear, fuel | Not supported: a no-T-Box 450NK did not share them |

## Get the APK
Every push is built by GitHub Actions. The newest APK and build log are on the `ci-output` branch.

## Licence
AGPL-3.0-or-later. The dash link is derived from OpenCfMoto, see NOTICE.
