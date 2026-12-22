# Scrcpy

An Android app to display and control other Android devices via ADB, like
[scrcpy](https://github.com/Genymobile/scrcpy) does from a computer.

- Video and audio streaming, multitouch, mouse wheel and physical keyboard forwarding
- Connection over the network (`adb tcpip`, or wireless debugging including pairing) or USB (as a USB host)
- The video codec is negotiated: codecs accelerated by the hardware of both devices are preferred
- No native code: the ADB protocol is implemented in Kotlin
- Plain XML views, using the theme of the system (One UI, MIUI, Material…)

This app requires Android 8. The controlled device requires Android 5 for video, and Android 11 for audio.

## Usage

**Network, Android 11 and later:** on the device to control, enable *Developer options > Wireless debugging*. The first
time, open *Pair device with pairing code* there, then tap *Pair* in the app and enter the displayed address, port and
code. Then connect to the address and port of the main *Wireless debugging* screen (this port changes regularly).

**Network, older versions:** run `adb tcpip 5555` from a computer after each reboot, then connect to the device address.

**USB:** enable *USB debugging* on the device to control and plug it into this one, with an OTG adapter if necessary.

While mirroring, the back gesture is forwarded to the device. Use the ✕ button to leave.

## Build

```bash
./gradlew assembleDebug testDebugUnitTest
```

GitHub Actions runs the same build on `main` and pull requests, and attaches the APKs to each run (_Actions_ → run →
_Artifacts_). The release APK is signed if the repository has these secrets:

- `SIGNING_KEYSTORE`: a PKCS12 keystore encoded in base64, containing a key with the alias `scrcpy`
- `SIGNING_PASSWORD`: its password

`LiveDeviceTest` also runs the ADB and scrcpy protocols from the computer against a real device, see its documentation:

```bash
ADB_TEST_DEVICE=192.168.1.2:5555 ./gradlew testDebugUnitTest --rerun --tests '*LiveDeviceTest*'
```

### Server

`app/src/main/assets/scrcpy-server` is the unmodified scrcpy 5.1 server (Apache License 2.0), built from the official
sources by `scripts/build-server.sh`. It is not byte-identical to the binary of the official release, which may be used
instead. The client and server versions must match exactly.

## Structure

| Package    | Content                                                                    |
|------------|----------------------------------------------------------------------------|
| `adb`      | ADB client: transports (TCP, TLS, USB), authentication, pairing, streams   |
| `protocol` | scrcpy protocol: server, media streams, control messages, codec negotiation |
| `media`    | Video and audio decoding                                                   |
| `ui`       | Activities                                                                 |

Only `UsbTransport`, `media`, `ui` and the classes at the root depend on Android; the rest is tested on the JVM.
[BouncyCastle](https://www.bouncycastle.org/) provides TLS 1.3 for wireless debugging, because pairing requires a feature
(keying material export) without public API on Android.
