# VoiceLink v0.2.0 validation
- Android Gradle debug build completed successfully using Android SDK 35 and JDK 17.
- Android APK signature, ZIP integrity, package version and alignment verified.
- 12 backend unit tests passed, including eight-hour default configuration and simulated expiry with shortened test durations, pairing timeout, frame delivery, inactivity expiry and role/disconnection checks.
- The session duration is eight hours after pairing, not eight hours of tested real-device runtime. Real phone microphone, playback, screen-lock, battery behavior and an eight-hour soak test are pending.
- The free-plan Render configuration is included. The relay is deployed from the repository; deployment verification is reported separately. Do not expose access tokens.
- Consent, foreground notifications with Stop, five-minute pairing expiration, and stop-on-disconnect remain enforced.
