# Architektúra

## Modulok és függőségek

```
                ┌──────────────────────── :app (Lumaia Remote) ────────────────────────┐
                │  LumaiaSystem = RemoteBackend  ·  CaptureService  ·  Compose UI       │
                └──┬─────────┬──────────┬──────────┬──────────┬──────────┬─────────────┘
                   │         │          │          │          │          │ (reflexió, opcionális)
               :camera  :streaming  :gimbal   :tracking   :remote      :obs
                   │         │          │          │          │          │
                   └─────────┴──────────┴────┬─────┴──────────┴──────────┘
                                           :core  (tiszta Kotlin: protokoll, modellek,
                                                   mozgásvezérlő, DUML, geometria, tracker)
   :diagnostics (külön APK) ── :gimbal, :uikit
```

- **`:core`** – nincs Android-függés; itt van minden biztonságkritikus logika (mozgásvezérlő, watchdog, határok,
  vészleállító, elakadás), így JVM-en unit tesztelhető.
- **`:remote`** – Ktor CIO szerver + webes felület (statikus fájlok a JAR-ban). Csak a `RemoteBackend` interfészt ismeri.
- **`:obs`** – `RemoteModule` megvalósítás: saját útvonal (`/obs`), saját hitelesítés (kulcs), saját oldal. Az app
  reflexióval tölti be (`LumaiaSystem.loadOptionalModule`), ezért a modul elhagyása (`-Plumaia.withObs=false`)
  semmilyen más kódot nem érint. Ugyanígy cserélhető pl. SRT/RTSP modulra.
- **`:camera`** – Camera2; három kimenet: stream-felület (WebRTC `SurfaceTexture`, 1080p), felvételi felület
  (MediaCodec persistent input surface, csak felvétel alatt célzott), JPEG. A felvétel útja nem érinti a hálózatot.
- **`:streaming`** – WebRTC: egy videóforrás, nézőnként külön `PeerConnection` és kódolóbeállítás (profil),
  digitális PTZ-kivágás csak a streamen, elemző-csap a trackingnek (≈10 fps, 320×180).
- **`:gimbal`** – BLE: keresés, GATT-munkamenet (soros műveletsor, időtúllépés), protokoll-ellenőrzés, kísérleti driver.
- **`:tracking`** – MediaPipe (CPU, eszközön), egyszálas, eldobja a képkockát ha foglalt – soha nem lassítja a kamerát.

## Adatfolyam

```
Camera2 ──► SurfaceTexture ──► WebRTC VideoSource ──► H.264 HW kódoló ──► PeerConnection(ok) ──► Safari / Chrome / OBS
   │                       └─► (≈10 fps) elemző-csap ──► TrackingEngine ──► CompositionController
   └──► MediaCodec (persistent surface) ──► MP4 (Filmek/LumaiaRemote)        │
AudioEngine (egy AudioRecord) ──► VideoRecorder (AAC) / szintmérő / WebRTC hang │
                                                                              ▼
Böngésző joystick ──► WS/DataChannel ──► LumaiaServer ──► LumaiaSystem.onJoystick ──► MotionController (50 ms tick)
                                                                                         │  └─► GimbalDriver (BLE, csak sebességparancs)
Telefon forgásérzékelő (game rotation vector, 50 Hz) ──► ImuPoseTracker ──► mért pozíció ─┘
```

**Pozicionálás (1.1.5-től):** a Középre, a presetek és a sorozatok zárt szabályozással mennek: sima pálya a
sebességparanccsal, a telefon mért helyzetével korrigálva (a késéssel eltolt referenciához), majd beállás fél fokon belülre.
A tengelyenkénti irányt, valódi sebességet és késést az `AxisCalibrator` méri lassú oda-vissza impulzusokkal. Védelmek:
csak élesítve; joystick/STOP azonnal megszakít; ha a mért helyzet a céltól távolodik vagy a mozgás a paranccsal
ellentétes → leállás és `wrong_direction` hiba; ha a mérés elvész → a mozgás leáll. A gimbal saját abszolút szögparancsát
(nem ellenőrzött) alapból nem használja.

## Biztonsági modell

- Csak helyi hálózat; nincs külső szolgáltatás, nincs felhő, nincs telemetria.
- Párosítás: 6 jegyű PIN vagy QR-titok (vezérlő / csak néző), IP-nkénti és globális hibaszámláló.
- Eszköztoken (32 bájt véletlen), a telefon csak a hash-t tárolja; visszavonható; 30 nap inaktivitás után lejár.
- Egyszerre egy vezérlő; átadás csak jóváhagyással; a nézők nem küldhetnek mozgás/kamera parancsot.
- OBS: külön kulcs, csak nézői jog, csak kulcskocka-kérés.
- Gimbal: nem küld ki nem dokumentált parancsot, nem írja a firmware-t, nem kapcsol ki védelmet.

## Fejlesztői parancsok

```bash
./gradlew test                                          # unit tesztek
./gradlew :app:assembleDebug :diagnostics:assembleDebug # APK-k
./gradlew -Plumaia.jvmOnly=true :remote:devServer       # webes felület kamera nélkül (port 8099)
node --test tools/webtest/unit.test.mjs                 # webes unit tesztek
NODE_PATH=$(npm root -g) node tools/webtest/smoke.cjs http://127.0.0.1:8099 <PIN> "<OBS URL>"   # böngészős smoke teszt
./gradlew :app:lintDebug                                # Android Lint
```

Build-kapcsolók: `-Plumaia.withObs=false` (OBS nélkül), `-Plumaia.allAbis=true` (univerzális APK),
`-Plumaia.jvmOnly=true` (csak a tiszta Kotlin modulok, Android SDK nélkül).
