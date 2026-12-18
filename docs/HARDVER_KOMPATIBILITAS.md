# Hardver-kompatibilitási jelentés

Állapot: **2026. december** · A kód lefordul, az automatikus tesztek zöldek, **valódi hardveren még nem
történt teszt**. Ez a dokumentum elkülöníti, mi igazolt forrásból, mi feltételezés, és mi nem lehetséges.

## 1. DJI Osmo Mobile SE – motorvezérlés

### Összefoglaló

| Kérdés | Válasz | Biztosság |
|---|---|---|
| Van hivatalos SDK az OM SE-hez? | **Nincs.** A DJI Mobile SDK v4 a kézi gimbalok közül csak a régi modelleket (Osmo Mobile 2-ig) kezelte; az MSDK v5 drónokra szól. | dokumentált |
| Vezérelhető hivatalosan Android appból? | Csak a DJI Mimo appból (aktiválás, firmware, gyári funkciók). | dokumentált |
| Van nyilvános, visszafejtett protokoll? | Igen: `alkersan/om-research` (MIT) – BLE szolgáltatás `FFF0`, értesítés `FFF4`, írás `FFF5`, DUML keretek, sebesség- és szögparancs. | nyilvános kutatás |
| Működik ez az OM SE-n? | **Nem igazolt.** A kutatás OM2/OM3/OM4-en készült. Az OM SE más hardvergeneráció (Bluetooth 5.1); eltérhet. | **ismeretlen** |
| A sebességparancs mértékegysége? | Nem dokumentált (példaérték 1500, idő 10 = 1 s). A diagnosztikával kalibrálni kell. | ismeretlen |
| Szögvisszajelzés (yaw/pitch/roll) olvasható? | A leírás nem dokumentálja; az app feltételezett dekódolást mutat, **csak felhasználói ellenőrzés után** használja. | ismeretlen |
| Portré/fekvő váltás, gyári ActiveTrack, gesztus, gombok távolról? | Nincs dokumentált parancs → **nem támogatott**. | – |
| Egyszerre DJI Mimo + Lumaia? | Nem: a gimbal egyszerre egy BLE kapcsolatot tart. | gyakorlat |
| `xaionaro-go/djictl` (CC0) | DJI eszközök BLE párosítás/kapcsolat kutatása; gimbal-mozgatást nem tartalmaz. | nyilvános kutatás |
| Apple DockKit | Újabb DJI gimbalok (pl. OM8) iOS-en DockKit-tel működnek – Androidon és OM SE-n nem releváns. | dokumentált |

### Amit a szoftver ennek megfelelően tesz

- **Semmilyen parancsot nem talál ki.** Csak a nyilvános leírás sebesség- (CMD 0x0C) és szögparancsát (CMD 0x14, relatív/abszolút) küldi, CRC8/CRC16 ellenőrzéssel (a CRC-implementáció a leírás tesztvektoraival ellenőrzött unit tesztekben).
- Kapcsolódás után GATT-ellenőrzés: ha a szolgáltatások nem egyeznek, a driver **passzív marad** (`protocol_not_found`).
- Motorparancs csak **élesítés (ARM)** után, és csak a diagnosztika jóváhagyása után ajánlott.
- Biztonság: 300 ms-os parancs-watchdog, rövid (300 ms) parancsablak – kapcsolatvesztéskor a gimbal magától is megáll; azonnali stop joystick elengedésekor, fókuszvesztéskor, vezérlő lecsatlakozásakor; vészleállító reteszeléssel; szoftveres pan/tilt határok; elakadás-érzékelés (csak ellenőrzött szögvisszajelzéssel); ismételt kapcsolatvesztésnél hibaállapot.
- A gimbal saját védelmeit (motor-túlterhelés, kalibráció, firmware-határok) **nem kerüli meg és nem kapcsolja ki**.
- Ismert időszakos gimbalhiba: a szoftver nem tudja megjavítani; hibaállapotban leállít és nem próbál „átlendülni” rajta.

## 2. Samsung Galaxy S21 FE

| Képesség | Megjegyzés |
|---|---|
| Camera2 / több objektív | az app futásidőben lekérdezi (logikai multi-kamera, ultraszéles, tele, előlap); csak a ténylegesen kínált módokat mutatja |
| Felvétel 4K/1080p/720p, 24/25/30/60 fps | felbontásonként a `MediaRecorder`/`StreamConfigurationMap` által hirdetett értékek; a 60 fps nem minden objektívnél és felbontásnál elérhető |
| H.264 / HEVC hardveres kódoló | HEVC csak ha a kódoló jelen van (futásidőben ellenőrizve) |
| Kézi ISO/záridő, kézi fókusz, AE/AWB zár, OIS, stabilizálás | képességfüggő (`MANUAL_SENSOR`, `LENS_INFO_MINIMUM_FOCUS_DISTANCE`, stb.) |
| Kézi fehéregyensúly (Kelvin) | `MANUAL_POST_PROCESSING` esetén, **közelítő** Kelvin→RGB erősítéssel (kísérleti) |
| HDR videó | a profilokat csak listázza; **HDR felvétel nincs megvalósítva** |
| Wi-Fi 6 (802.11ax), 5 GHz | ajánlott; hotspot módban a sáv a telefontól függ |
| Hőkezelés | Android hőállapot + hőmérsékleti tartalék alapján stream-csökkentés |
| 16 KB-os memórialapok | a MediaPipe natív könyvtárai nem 16 KB-ra igazítottak – az S21 FE 4 KB-os lapokat használ, nem érinti |

Egyidejű használat (kamera + felvétel + stream + mikrofon) **hardveren nincs kipróbálva**. Különösen ellenőrizendő:
a rögzítő MediaCodec bemeneti felület és a stream-felület egyidejű kamera-kimenete 4K-nál, valamint a közös mikrofonhang
WebRTC-be juttatása (két egyidejű AudioRecord ugyanabban az appban).

## 3. Vezérlő eszközök

| Eszköz | Böngésző | Megjegyzés |
|---|---|---|
| iPhone | Safari (iOS 16+ ajánlott) | WebRTC + H.264 hardveres dekódolás; hang csak érintés után; háttérbe kerüléskor a vezérlő azonnal stopot küld és a szerver is leállít |
| iPad | Safari | dashboard elrendezés, billentyűparancsok külső billentyűzettel |
| Windows laptop | Chrome / Edge | vezérlő, monitor, OBS-vevő, gamepad (Gamepad API) |

A webes felület automatikus tesztje Playwright + Chromium iPhone/iPad nézetemulációval fut – **valódi Safarin nem** tesztelt.

## 4. Hálózat

| Elem | Megjegyzés |
|---|---|
| Intel AX201 (laptop) | Wi-Fi 6; a Windows mobil hotspot 5 GHz-en csak akkor megy, ha a meghajtó engedi („Bármely elérhető” / „5 GHz” opció) |
| Kliens-izoláció | routereken/vendéghálózaton gyakori → lásd hibaelhárítás |
| 35 m beltéren, zsúfolt környezetben | **nem garantált**; 5 GHz rálátással általában elérhető, falakon át kevésbé. Mérési eljárás: [HALOZATI_TESZT.md](HALOZATI_TESZT.md) |
| Internet | nem kell; a szerver csak a helyi hálózaton figyel, nincs nyilvános elérés, nincs felhő |

## 5. Források

- alkersan/om-research – DJI Osmo Mobile BLE protokoll kutatás (MIT): https://github.com/alkersan/om-research
- xaionaro-go/djictl – DJI BLE kapcsolat kutatás (CC0): https://github.com/xaionaro-go/djictl
- DJI Osmo Mobile SE specifikáció: https://www.dji.com/osmo-mobile-se/specs
- DJI Osmo Mobile SE GYIK (aktiválás, DJI Mimo): https://www.dji.com/osmo-mobile-se/faq
- DJI Mobile SDK (v4 / v5 dokumentáció): https://developer.dji.com/mobile-sdk/
- Apple DockKit: https://developer.apple.com/documentation/dockkit
- Android Camera2: https://developer.android.com/media/camera/camera2
- WebRTC Android build (Stream, Apache-2.0): https://github.com/GetStream/webrtc-android
- MediaPipe Tasks – Object/Face Detector: https://ai.google.dev/edge/mediapipe/solutions/vision/object_detector
