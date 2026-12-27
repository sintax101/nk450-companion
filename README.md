# NK450 Companion

Unofficial Android companion app for the CFMoto 450NK (2024, no T-Box), tested against a Galaxy S25 Ultra.

**Stage: turn-by-turn navigation.** It draws its own map, encodes it and sends it to the MotoPlay
dash without Android Auto and without keeping the phone screen on.

| Feature | Status |
| --- | --- |
| Dash connection | Implemented and seen working on a 2024 450NK (version 0.2.0) |
| Map drawing with the phone locked | Implemented, tested on an emulator, not hardware-verified |
| Turn-by-turn and rerouting | Implemented, tested on an emulator, not hardware-verified |
| Places shared from Google Maps | Implemented, tested with sample text, not with a real short link |
| Trip recording, trip map, GPX | Implemented, tested on an emulator |
| Fuel log, range, cost per km | Implemented, tested on an emulator, relies on what the rider types |
| Starting by itself | Implemented, background start tested on an emulator, the bike's Bluetooth signal not tested |
| Offline map, riding style, night colors | Implemented, tested on an emulator |
| Saved places, gas stations, stop on the way | Implemented, partly tested on an emulator |
| Maintenance reminders | Implemented, tested on an emulator |
| Handlebar buttons | Experimental, never tested with the bike |
| Backup and restore | Implemented, tested on an emulator without the file picker |
| Google map with traffic on the phone screen | Implemented, not verified: needs an API key and a real phone. Never used on the dash |
| Voice | Left out on purpose |
| Live traffic on the dash | Not supported: no free source allows it |
| RPM, gear, fuel level | Not supported: a no-T-Box 450NK did not share them |

## Get the APK
Every push is built by GitHub Actions. The newest APK and build log are on the `ci-output` branch.

## Licence
AGPL-3.0-or-later. The dash link is derived from OpenCfMoto, see NOTICE.
