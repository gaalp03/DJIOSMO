# Lumaia Remote

Vezeték nélküli, távvezérelt kamera- és gimbalrendszer **Samsung Galaxy S21 FE** telefonra és
**DJI Osmo Mobile SE** gimbalra. A telefon a kamera és a szerver; vezérlő bármelyik böngésző lehet a
helyi Wi-Fi-n: **iPhone Safari, iPad Safari, Windows laptop Chrome/Edge** – akár egyszerre többen.
Felhő, előfizetés és internet nélkül működik. Az OBS-integráció opcionális, külön modul.

> **Fontos, őszinte összefoglaló:** a kód lefordul, az automatikus tesztek lefutnak, de **valódi
> telefonon, gimbalon és hálózaton még semmi nem lett kipróbálva**. A DJI Osmo Mobile SE motorvezérlése
> egy nem hivatalos, nyilvánosan visszafejtett Bluetooth protokollra épül, amit az OM SE-n senki nem
> igazolt – ezért kísérleti, és csak a diagnosztikai APK-val elvégzett teszt után használható.
> Részletek: [docs/FUNKCIO_ALLAPOT.md](docs/FUNKCIO_ALLAPOT.md), [docs/HARDVER_KOMPATIBILITAS.md](docs/HARDVER_KOMPATIBILITAS.md).

## Letöltés fordítás nélkül

Kész APK-k a GitHub Release-ben, közvetlenül a telefonra tölthetők.
A Release-t a repó saját GitHub Actions workflow-ja készíti el (fordítás a GitHub szerverén, nálad semmi):

1. Nyisd meg: <https://github.com/gaalp03/DJIOSMO/actions/workflows/release-apks.yml>
   (mobilon, ha nem látszik a gomb: böngésző menü → *Asztali nézet*).
2. **Run workflow** → a tag maradhat `v1.1.5-hwtest.7` → **Run workflow**.
3. Kb. 10–15 perc múlva a lenti linkek élnek. Ha a link még 404-et ad, a workflow még fut vagy nem indult el.


- [Lumaia-Remote-v1.1.5.apk](https://github.com/gaalp03/DJIOSMO/releases/download/v1.1.5-hwtest.7/Lumaia-Remote-v1.1.5.apk) – fő app
- [Lumaia-Diagnostics-v1.0.1.apk](https://github.com/gaalp03/DJIOSMO/releases/download/v1.1.5-hwtest.7/Lumaia-Diagnostics-v1.0.1.apk) – gimbal Bluetooth diagnosztika

Hardverteszt lépésről lépésre: [docs/HARDVER_TESZT.md](docs/HARDVER_TESZT.md)

## Gyors kezdés (saját build)

1. **Build (Windows):** dupla katt a `build.bat`-ra → kész APK-k a `dist\` mappában.
   (Linux/macOS: `./gradlew assembleDebug`.) Részletek: [docs/TELEPITES.md](docs/TELEPITES.md)
2. Telepítsd a telefonra a `Lumaia-Remote-vX.Y.Z.apk`-t (és a gimbalhoz a `Lumaia-Diagnostics-vX.Y.Z.apk`-t). Új verzió a régire telepíthető, ha a buildnél ott volt az aláíró kulcs (`signing/README.md`).
3. Indítsd el a Lumaia Remote-ot, add meg az engedélyeket, a párosító QR magától feljön (később: **QR** gomb a felső sávban).
4. iPhone/iPad: olvasd be a QR-kódot a Kamera appal → a vezérlő megnyílik Safariban.
   Laptop: nyisd meg a kiírt címet, pl. `http://192.168.137.23:8080`, és írd be a PIN-t.

| Oldal | Mire jó |
|---|---|
| `http://TELEFON-IP:8080/control` | Vezérlő (iPhone fekvő / iPad dashboard / laptop) – joystick, felvétel, zoom, fókusz, presetek |
| `http://TELEFON-IP:8080/monitor` | Csak nézőkép (nem vezérel) |
| `http://TELEFON-IP:8080/obs?k=KULCS` | Tiszta, overlay nélküli OBS Browser Source (opcionális modul; a kulcsot a telefon mutatja) |
| `http://TELEFON-IP:8080/tools/network` | Hálózati teszt: késés, átvitel, videóprofil-teszt, 35 m-es mérési napló |
| `http://TELEFON-IP:8080/tools/clock` | Ezredmásodperces óra a valódi (glass-to-glass) késés méréséhez |

Ha a 8080-as port foglalt, a szerver a 8081–8090 közül az első szabadot használja (a telefon kiírja).

## Dokumentáció

| Dokumentum | Tartalom |
|---|---|
| [docs/TELEPITES.md](docs/TELEPITES.md) | Build, telepítés, első indítás, párosítás, Samsung-beállítások |
| [docs/OBS_UTMUTATO.md](docs/OBS_UTMUTATO.md) | OBS Studio beállítása lépésről lépésre |
| [docs/HIBAELHARITAS.md](docs/HIBAELHARITAS.md) | Hibaelhárítás (hálózat, kliens-izoláció, stream, gimbal, melegedés) |
| [docs/HARDVER_TESZT.md](docs/HARDVER_TESZT.md) | **Hardverteszt lépésről lépésre** (letöltés, telepítés, csak-olvasó Bluetooth teszt, motorteszt, kamera, 35 m) |
| [docs/GIMBAL_DIAGNOSZTIKA.md](docs/GIMBAL_DIAGNOSZTIKA.md) | A Bluetooth diagnosztikai APK használata, a motorteszt biztonságos menete |
| [docs/HARDVER_KOMPATIBILITAS.md](docs/HARDVER_KOMPATIBILITAS.md) | Kompatibilitási jelentés: mi igazolt, mi nem, forrásokkal |
| [docs/FUNKCIO_ALLAPOT.md](docs/FUNKCIO_ALLAPOT.md) | Funkciónkénti állapot: tesztelt / hardverteszte vár / kísérleti / nem támogatott / nincs kész |
| [docs/HALOZATI_TESZT.md](docs/HALOZATI_TESZT.md) | Hálózati tesztelési eljárás és a 35 m-es valós teszt |
| [docs/PROTOKOLL.md](docs/PROTOKOLL.md) | HTTP/WebSocket protokoll, parancskatalógus, a gimbal BLE keretformátum |
| [docs/ARCHITEKTURA.md](docs/ARCHITEKTURA.md) | Modulok, adatfolyam, biztonsági modell, fejlesztői parancsok |
| [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) | Felhasznált nyílt forrású komponensek és licencek |

## Modulok

```
:core         tiszta Kotlin – protokoll, modellek, mozgásvezérlő (watchdog, gyorsítás, vészleállítás), DUML, tracking-matek
:remote       tiszta Kotlin – beágyazott HTTP/WebSocket szerver, párosítás, vezérlő-átadás, webes felület
:obs          tiszta Kotlin – OPCIONÁLIS OBS vevőoldal (elhagyható: -Plumaia.withObs=false)
:camera       Android – Camera2, helyi felvétel (MediaCodec), hang, akku/hő/tárhely
:streaming    Android – WebRTC (H.264, alacsony késés), profilok, adaptív bitráta, digitális PTZ
:gimbal       Android – BLE gimbal driver (kísérleti) + diagnosztika
:tracking     Android – eszközön futó személy/arc detektálás (MediaPipe), mozgásérzékelés
:uikit        Android – közös Compose téma
:app          Android app – Lumaia Remote
:diagnostics  Android app – önálló Bluetooth diagnosztikai APK
```

## Fejlesztés

```bash
./gradlew test                                   # minden unit teszt (JVM + Android library)
./gradlew assembleDebug                          # mindkét APK
./gradlew -Plumaia.jvmOnly=true :remote:devServer # webes felület fejlesztése kamera nélkül (port 8099)
node --test tools/webtest/unit.test.mjs          # webes unit tesztek
```
