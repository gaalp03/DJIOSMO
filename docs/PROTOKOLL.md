# Protokoll

Minden forgalom a helyi hálózaton, HTTP-n és WebSocketen megy (alapport 8080). Internet és felhő nincs.
A szerver (`:remote`) nem ismeri a kamerát/streamet/gimbalt: mindent a `RemoteBackend` interfészen át ér el
(`core/src/main/kotlin/app/lumaia/core/api/Backend.kt`), amit az Android app (`LumaiaSystem`) valósít meg.

## 1. HTTP

| Végpont | Hitelesítés | Leírás |
|---|---|---|
| `GET /`, `/pair` | – | párosító oldal (PIN-billentyűzet, QR `#k=` titok) |
| `GET /control`, `/monitor`, `/tools/network`, `/tools/clock` | token a böngészőben (`localStorage`) | webes felületek |
| `POST /api/pair` | – (IP-nként 5 hiba → zárolás) | `{pin}` vagy `{secret}` + `{name}` → `{token, grants}` |
| `GET /api/session` | `Authorization: Bearer <token>` | jogosultságok |
| `POST /api/logout` | token | eszköz kijelentkeztetése |
| `GET /api/info`, `/api/ping` | – | alkalmazásnév/verzió, élő-e |
| `GET /api/net/download`, `POST /api/net/upload` | token | átviteli teszt |
| `GET /obs?k=KULCS` | OBS-kulcs | opcionális OBS modul (csak ha be van építve) |

Biztonság: tokenből csak SHA-256 hash tárolódik; `Content-Security-Policy` (`script-src 'self'`), `Referrer-Policy: no-referrer`;
a QR-titok az URL `#` részében utazik, így nem kerül szervernaplóba.

## 2. WebSocket `/ws`

JSON üzenetek, `t` mező a típus. Az első üzenet kötelezően `hello`.

**Kliens → szerver**

| `t` | Mezők | Leírás |
|---|---|---|
| `hello` | `token`, `role` (`controller`/`viewer`), `name` – vagy OBS: `role:"obs"`, `obsKey`, `profile` | belépés |
| `ping` | `id`, `ts` | késésmérés → `pong` (`srv` szerveridő) |
| `joy` | `seq`, `x`, `y` (−1…1), `z` (zoom sebesség −1…1) | joystick, csak az aktív vezérlőtől; ~30 Hz |
| `focus` | `state:"lost"` | a vezérlő oldal háttérbe került → azonnali stop |
| `cmd` | `id`, `name`, `args` | parancs (3. pont) → `ack` `{id, ok, error?, data?}` |
| `control.request` / `control.release` / `control.respond` | `requestId`, `accept` | vezérlés kérése / átadása |
| `rtc.request` | `profile` | videó munkamenet indítása (a telefon küldi az ajánlatot) |
| `rtc.answer`, `rtc.ice` | `sdp` / `candidate`, `sdpMid`, `sdpMLineIndex` | WebRTC jelzés |
| `rtc.profile`, `rtc.stop` | `profile` | profilváltás / leállítás |

**Szerver → kliens:** `welcome`, `state` (teljes `SystemState`, változáskor), `telemetry` (~12 Hz: hangszint, FPS, zoom,
gimbal szög/mód, felvételi idő, tracking-dobozok), `session` (kliensek, ki vezérel), `control.requested/pending/denied`,
`rtc.offer`, `rtc.ice`, `rtc.state`, `rtc.error` (`unavailable` / `limit`), `ack`, `pong`, `denied`.

**DataChannel `ctrl`** (rendezetlen, újraküldés nélkül): a `joy` és `ping` üzenet ezen is mehet – a videóval egy úton,
de a késleltetett csomagot nem küldi újra, így egy elavult joystick-érték soha nem érkezik meg később.

## 3. Parancsok (`cmd`)

Csak az aktív vezérlő küldheti, kivéve: `gimbal.estop` és `stream.keyframe` (minden párosított eszköz). OBS-kliens csak `stream.keyframe`.
Hibakódok: `not_controller`, `unknown_command`, `bad_args`, `unsupported`, `busy`, `not_ready`, `gimbal_unavailable`,
`gimbal_not_armed`, `gimbal_fault`, `gimbal_unverified` (nincs még érvényes keret a gimbalról), `gimbal_not_calibrated` (Középre/pozíció kalibrálás előtt), `gimbal_no_position` (nincs mért pozíció), `gimbal_roll_unavailable` (a dőléstengely nem reagált), `recording_active`, `storage_full`, `internal`.

| Csoport | Parancs → argumentumok |
|---|---|
| Kamera | `camera.lens {id}` · `camera.rescan` (kamerák újrakeresése; az eredmény a `camera.scan` állapotmezőben: `listedIds`, `failed`, `backAvailable`) · `camera.zoom {ratio}` vagy `{rate}` · `camera.focus.tap {x,y}` · `camera.focus.mode {mode: auto/locked/manual}` · `camera.focus.manual {value 0…1}` · `camera.ev {index}` · `camera.ae.lock {locked}` · `camera.awb.lock {locked}` · `camera.exposure.mode {mode}` · `camera.exposure.manual {iso?, exposureNs?}` · `camera.wb.mode {mode}` · `camera.wb.kelvin {kelvin}` · `camera.stabilization {mode}` · `camera.ois {enabled}` · `camera.torch {enabled}` · `camera.orientation {mode: auto/landscape/portrait}` |
| Felvétel | `camera.fps {fps}` · `camera.record.size {width,height}` · `camera.record.codec {codec: h264/hevc}` · `camera.record.bitrate {mbps}` · `record.start` · `record.stop` · `record.toggle` · `photo.capture` · `timelapse.start {intervalSec}` · `timelapse.stop` |
| Hang | `audio.input {id}` · `audio.source {source}` · `audio.stream {enabled}` |
| Stream | `stream.keyframe` · `stream.bitrate.max {kbps 1000…25000}` · `stream.profile.default {profile}` · `camera.eptz {enabled?, x?, y?, zoom?}` (digitális PTZ, csak a streamen) |
| Gimbal | `gimbal.connect` (keresés + csatlakozás: a megjegyzett vagy az FFF0-t hirdető gimbalra; csak hallgat) · `gimbal.arm` · `gimbal.disarm` · `gimbal.estop` · `gimbal.rearm` · `gimbal.recenter` (kalibrálás után, zárt szabályozás) · `gimbal.home` („Itt a közép”; a telefon-szenzort horgonyozza) · `gimbal.calibrate` (automatikus kalibrálás, élesítve) · `gimbal.calibration.reset` · `gimbal.horizon.level` · `gimbal.automation.stop` (a kalibrálást is leállítja) · `gimbal.config {maxSpeedDps, sensitivity, expo, deadzone, invertX, invertY, accelDps2, decelDps2, yawMin, yawMax, pitchMin, pitchMax, trackingMaxSpeedDps, speedScale}` · `gimbal.horizon {deltaDeg}` · `gimbal.preset.goto/save/update/delete {slot 1…8, name?, transitionMs?}` · `gimbal.sequence.runInline {steps:[{slot,durationMs,holdMs}], loop}` · `gimbal.sequence.save/run/delete {id,…}` · `gimbal.panorama.start {speedDps, spanDeg, pingPong}` |
| Tracking | `tracking.enable {enabled}` · `tracking.target {target: person/face}` · `tracking.actuation {actuation: digital/physical}` · `tracking.composition {composition: center/thirds_left/thirds_right}` · `tracking.sensitivity {value 0…1}` · `tracking.select {x,y}` · `tracking.clear` · `motion.detect {enabled, autoRecord}` |
| Eszköz | `device.dim {enabled}` |
| Szerver | `auth.devices` · `auth.revoke {deviceId}` · `auth.rotatePin` · `session.kick {clientId}` |

Koordináták: `x`, `y` normalizált 0…1 a vezérlőn **látott** képen; ha a digitális PTZ aktív, a telefon visszaszámolja a teljes képre.

## 4. Mozgásbiztonság (`MotionController`)

- Tick: 50 ms. Parancsablak: 300 ms (a gimbal egy sebességparancsot legfeljebb ennyi ideig hajt végre).
- Watchdog: ha 300 ms-ig nincs friss joystick-adat kitérített karral → azonnali stop.
- Stop: joystick elengedése (lassítási rámpával), `focus:lost`, vezérlő lecsatlakozása/átadás (`haltNow`, rámpa nélkül), `gimbal.estop` (reteszel, csak `gimbal.rearm` + `gimbal.arm` oldja).
- Szoftveres határok (yaw/pitch min/max), a határ előtt lassít.
- Elakadás: ellenőrzött szögvisszajelzés mellett, ha parancs ellenére 1,5 s-ig nem mozdul → `stall` hiba.
- Kapcsolat: 3 kapcsolatvesztés rövid időn belül → `link_unstable` hiba; visszajelzés kiesése mozgás közben → `feedback_lost`.
- Joystick-sorszám: régebbi `seq` figyelmen kívül marad (átrendeződött csomagok ellen).

## 5. Gimbal BLE keret (nyilvános forrásból, OM SE-n nem igazolt)

Forrás: https://github.com/alkersan/om-research (MIT).

| Elem | Érték |
|---|---|
| Szolgáltatás | `0000fff0-0000-1000-8000-00805f9b34fb` |
| Értesítés / írás | `…fff4…` / `…fff5…` (írás válasz nélkül) |
| Keret | `55 | hossz | 04 | CRC8(fejléc) | küldő | fogadó | sorszám(LE16) | attribútum | cmd_set | cmd_id | adat | CRC16(LE)` |
| CRC8 / CRC16 | DUML (CRC8 kezdőérték 0x77; CRC16 kezdőérték 0x3692) – a leírás mintakereteivel unit tesztelve |
| Forgatás | `cmd_set 0x04`; `cmd_id 0x0C` sebesség (mód `0x80`), `0x14` szög (`0x04` relatív, `0x05` abszolút); adat: yaw, roll, pitch (int16 LE, 0,1° vagy sebességegység), mód, idő (0,1 s) |
| Akku | `cmd_set 0x05`, `cmd_id 0x06` (dekódolva, nem kritikus) |
| Szögjelentés | **nem dokumentált**; feltételezett `0x04/0x05` dekódolás csak felhasználói ellenőrzés után |

A kód: `core/.../gimbal/Duml.kt`, `OsmoMobileProtocol.kt`, `gimbal/.../OsmoMobileBleDriver.kt`.
