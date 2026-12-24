# VoiceLink — Android live audio sharing POC

VoiceLink streams live audio from one consenting Android device to one explicitly paired receiver, across different internet connections. It is intended for a room intercom or audio monitor where everyone present has agreed to the session.

## What's included

- One native Android Java app (Android 8.0/API 26 and above), with Transmit and Receive modes.
- Microphone foreground service started by a visible activity and explicit local tap.
- Media playback foreground service on the receiver.
- Persistent notification with a Stop action, screen-lock support designed through Android foreground services, and a bounded wake lock during the user-initiated session.
- Built-in Render relay address; owner-approved pairing generates role-specific device credentials automatically and stores them using Android Keystore AES-GCM encrypted private preferences. Forget saved credentials from the app while idle. Explicit local consent is required every session; no session or consent is restored automatically.
- Live elapsed-session timer in the app and foreground notification; validated TLS only via WSS.
- FastAPI relay, Docker Compose and Caddy automatic HTTPS deployment configuration.
- Live only: no audio files, databases, history or remote microphone commands.
- Sessions end on disconnect, Stop, swipe-away, disabled notifications, or eight hours after pairing; start both devices again to reconnect. An unpaired receiver expires after five minutes. The relay also ends sessions if no audio frames arrive from the transmitter for ten seconds.

## Architecture

```
Phone A (Transmit)                      Phone B (Receive)
  explicit local Start                    explicit local Start
  AudioRecord (16 kHz PCM)                AudioTrack (speaker/headphones)
       |                                        ^
       | WSS, transmitter token                 | WSS, receiver token
       +-------> Caddy TLS -> FastAPI relay -----+
```

The receiver opens the session first. The relay allows exactly one paired receiver and one transmitter. A transmitter never begins capturing audio until the relay verifies its token and a receiver is waiting. Neither device can remotely activate the other device's microphone.

Audio format: signed little-endian PCM16 mono at 16 kHz, 640 bytes per 20 ms frame. Raw audio payload is about 256 kbps (115 MB/hour) per internet leg, before network overhead. The POC deliberately uses PCM instead of Opus for simplicity. Small queues discard stale frames rather than storing a recording.

The relay terminates TLS and can see the live audio in memory; this is **not end-to-end encryption**. Use only a server that you own or trust. No public room IDs or anonymous listening are supported. Both devices must be authenticated with separate secret tokens. This is a single-pair POC, not a production multi-user service.

## Cloud configuration and V3 setup

The app has no relay-address or private-token input fields. It uses the existing Render relay automatically. For a new phone, select Transmit or Receive and tap **Pair this device**. A temporary eight-character device code appears. Open the [owner approval page](https://voicelink-poc-relay.onrender.com/pairing), enter that device code and the existing owner token for its chosen role, and approve. You can use another device or the app's Open owner approval page button. The owner token is never packaged in the APK; it is only used for administrator authorization. Approval cannot start audio.

The phone receives a separate signed, role-scoped device credential automatically and encrypts it at rest with Android Keystore. The enrollment request expires after five minutes and can be redeemed once. Pending requests are held in RAM and lost if the free relay restarts; simply request a fresh code. The signed device credential remains valid for 90 days, including across relay restarts, unless the owner's corresponding role token is rotated. Use Forget saved credential while idle to clear local authorization; rotate a role's owner token to revoke all its credentials on the server. There is no durable per-device revocation list in this POC.

Audio and consent are never persisted. The original local consent, two-device pairing, visible foreground notification, Stop action, and eight-hour session cap remain in effect. The receiver must still start its session before the transmitter. The legacy authenticated V1/V2 apps remain supported.

The V3 branch includes an Android CI build workflow. Its artifact is a debug-signed APK. Debug signing keys may differ between build machines; if an update cannot be installed over the prior APK, uninstall the previous debug build and reinstall (this clears saved settings). For self-hosting, change both relay and enrollment URLs in the Android source before building.

## 1. Deploy the relay

Requirements: a Linux VM/server you own, Docker Engine with the Compose plugin, Python 3, and a public DNS hostname you control. Both Android phones need internet connectivity. The server must be reachable on TCP 80 and 443 for automatic TLS. The backend port 8000 stays internal to the Compose network.

From the unzipped project root on your server:

```bash
./setup-env.sh voice.your-domain.com
docker compose up -d --build
docker compose ps
curl https://voice.your-domain.com/health
```

Replace `voice.your-domain.com` with your actual DNS hostname pointing at the server's public IP. Wait for a trusted HTTPS certificate; don't bypass certificate checks. Expected health response: `{"status":"ok"}`.

The setup script generates two distinct 256-bit random access tokens in a private .env file. Use the value of TRANSMIT_TOKEN only on the transmitting device, and RECEIVE_TOKEN only on the receiving device. Transfer keys through a secure channel. Do not commit, share screenshots of, or publish .env. Rotate both tokens if exposed, then recreate the relay container using `docker compose up -d --force-recreate relay`.

For logs: `docker compose logs --tail=50 relay caddy`.
To stop: `docker compose down`.

## 2. Build the Android APK

The zip contains Android source, not a prebuilt APK. Use your Ubuntu laptop or another machine with Android Studio installed.

1. In Android Studio SDK Manager, install Android SDK Platform 35 and SDK Build Tools.
2. Set the Gradle JDK to JDK 17; this project uses AGP 8.7.3 and Gradle 8.9.
3. Open the project's `android/` directory as an Android project.
4. If Android Studio requests a Gradle distribution, select a local Gradle 8.9 installation. Alternatively, download Gradle 8.9 from the official Gradle distribution site, install it, and run the following in the `android/` directory to generate the standard wrapper and build:

```bash
gradle wrapper --gradle-version 8.9
./gradlew assembleDebug
```

If building from the terminal, ensure ANDROID_HOME points to the SDK, JAVA_HOME to JDK 17, or put the SDK location in `android/local.properties` (`sdk.dir=/absolute/path/to/Android/Sdk`).

You can also use Android Studio's Build APK(s) action after Gradle sync. The debug APK will be at `android/app/build/outputs/apk/debug/app-debug.apk`.

Install this same APK on both of your Android devices. ADB is optional:
```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
Run the adb command from `android/` with one authorized USB-connected device, and repeat for the other. Or transfer the built APK to each device and install it with their owner's permission.

The project uses the official Android microphone foreground service mechanism. No hidden microphone access, notification suppression, reboot auto-start, remote activation, permission bypass or automatic reconnect is implemented.

## 3. Test with two phones

1. Phone B: open VoiceLink, select **Receive**, pair the receiver device if not already authorized, and confirm authorization. Tap **Start listening**. Grant notification permission, then tap Start again if needed. It should show waiting for the transmitter.
2. Phone A: open VoiceLink, select **Transmit**, pair the transmitter device if not already authorized, and confirm that everyone present agrees. Tap **Start sharing**, grant notifications and microphone access as requested, then tap Start again after each permission grant. The app starts sharing live audio after successful pairing.
3. Keep the phones in separate rooms to avoid acoustic feedback. Speak normally near Phone A with everyone's consent.
4. Lock Phone A's screen while the session is active. Confirm Phone B continues playing, and Phone A continues to display system microphone/foreground notification indicators as supported by the device.
5. Test using different networks, e.g. Wi-Fi on Phone A and mobile data on Phone B. Establish a new session after changing networks.
6. Use the Stop action on the transmitter's notification. Both phones must stop sharing/listening.
7. Repeat with a wrong token (rejected), notifications disabled (blocked), receiver disconnected (ends the session), and session timeout.

### Expected limitations

A foreground service can continue after locking the screen, but the OS, device vendor battery controls, permission changes, calls, loss of connectivity and force-stop may terminate or interrupt it. Force-stop cannot be bypassed and VoiceLink will not restart on its own. Each locally approved session has an eight-hour maximum; the separate five-minute pairing window prevents indefinite unpaired waiting. The notification displays elapsed live sharing time. Eight-hour reliability must be tested on real devices. This build needs real-device testing across Android versions and OEMs. Receiver audio focus/interruption handling, stronger authentication, audit controls, E2E encryption, Opus/WebRTC and measured battery/latency behavior are follow-on work. Do not deploy as a production or covert monitoring tool.

## 4. Run the backend tests locally

From `relay/`:
```bash
python3 -m venv .venv
source .venv/bin/activate
pip install -r requirements-test.txt
python -m unittest -v test_relay.py
```

The test suite checks frame delivery, authentication, role separation, disconnect behavior, invalid frame rejection, no remote commands, single receiver and expiry. To test URL/token validation independently without the Android SDK, from the project root:
```bash
mkdir -p /tmp/voicelink-java-check
javac -d /tmp/voicelink-java-check android/app/src/main/java/com/voicelink/poc/SessionConfig.java android/checks/SessionConfigTest.java
java -cp /tmp/voicelink-java-check com.voicelink.poc.SessionConfigTest
```

## 5. Troubleshooting

- **Pairing rejected:** ensure the receiver is started first, each device uses its own token, and no other session occupies the relay. Stop and restart both devices manually.
- **TLS failure:** check DNS, inbound HTTPS access and Caddy certificate issuance. The app requires WSS with a valid trusted certificate.
- **Microphone not available:** open the transmitter app, verify microphone and notification permission, and tap Start from the visible screen.
- **No playback:** check volume and output routing; keep devices physically separated to prevent feedback.
- **Screen lock stops a session:** check device-specific behavior and test with Logcat, without hiding indicators or overriding operating-system safety controls. POC behavior is not guaranteed on all Android models.

Android official references:
- https://developer.android.com/develop/background-work/services/fgs/service-types
- https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start
- https://developer.android.com/build/releases/agp-8-7-0-release-notes
