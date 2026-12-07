# WIFI Analyst

Android project built from Java + WebView, with Arabic default language and dark default theme.

## Included sections
- DNS Analyzer: 167 Turkish DNS entries from the supplied TurkeyDnsTester project, selected public resolvers, and the two requested Turkish addresses (213.74.0.1 and 213.74.1.1).
- Custom DNS entries: add an IPv4 address and optional label; saved locally and included in tests.
- MTU Analyzer, Packet Loss, Speed Test, IP/ISP, connected-device scan, Wi-Fi signal, router details, report, and history.
- Arabic/English and dark/light preferences saved locally.

## Build APK with GitHub Actions
1. Create a new GitHub repository.
2. Upload the contents of this folder (not the folder wrapper).
3. Open Actions → Build WIFI Analyst APK → Run workflow.
4. Download `WIFI-Analyst-APK` from the completed workflow's Artifacts section.

APK output: `app/build/outputs/apk/debug/app-debug.apk`

## Technical notes
- Router model/vendor and MAC details are not guaranteed: Android and router networks may hide them.
- Wi-Fi SSID/BSSID may require location permission and location services on some Android versions.
- MTU DF ping support depends on the Android build; unsupported DF tests may show failures.
- LAN discovery is best-effort and only detects devices that respond to probes.
- Speed test uses Cloudflare's public speed test endpoints; IP/ISP lookup uses ipapi.co.
- The app does not change router settings or the phone's network MTU.
