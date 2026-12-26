# Glass Mail (stage 1)

## Requirements
Android Studio that supports AGP 8.13, JDK 17, Android SDK Platform 36, an Android 16+ device or emulator.

## Run
1. Unzip and open the `GlassMail` folder in Android Studio.
2. Let Gradle sync (needs internet), then press Run.
Command line (with Gradle 8.13 installed): `gradle :app:assembleDebug`

Screenshots are blocked on purpose (`FLAG_SECURE` in MainActivity).

## Status
Not yet compiled or tested.

- [x] Liquid Glass floating bar (AGSL blur + edge refraction)
- [x] Inbox, folders, message, search, draft compose (demo data, in memory)
- [ ] Figma-exact layout, widgets and animations
- [ ] Room, Hilt, DataStore, WorkManager, modules
- [ ] Gmail / Outlook / IMAP accounts, sync, sending, attachments
- [ ] Notifications, Glance widgets, settings
- [ ] App lock, encryption, HTML sanitising
- [ ] Tests and remaining documents
