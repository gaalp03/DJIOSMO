# Funkcióállapot

Jelölések:

| Jel | Jelentés |
|---|---|
| ✅ | **Megvalósítva és tesztelve** – automatikus teszt (unit / integrációs / böngészős) igazolja, hardver nélkül tesztelhető részeknél |
| 🟡 | **Megvalósítva, hardveres tesztre vár** – lefordul, lint-hibamentes, de valódi telefonon / hálózaton még nem futott |
| 🟢 | **Valódi hardveren igazolva** – a tulajdonos tesztjén ténylegesen működött (dátummal, riport alapján) |
| 🧪 | **Kísérleti** – nem hivatalos vagy nem igazolt alapokra épül; csak ellenőrzés után használható |
| ⛔ | **Nem támogatott** – technikailag nem lehetséges ismert/dokumentált módon |
| ❌ | **Nincs megvalósítva** |

**1.1.5 (Középre és kalibrálás):** az 1.1.4-ig a Középre és a presetek a gimbal abszolút szögparancsát küldték, amit
OM SE-n soha senki nem ellenőrzött, a pozíciót pedig csak becsülte az app. 1.1.5-től ezek a telefon saját forgásérzékelőjével
mért, zárt szabályozással mennek, a tengelyek irányát és sebességét pedig automatikus kalibrálás méri. Szimulációban
tesztelve; valódi gimbalon még **nem** – lásd a HARDVER_TESZT „F” lépését.

**1.1.6 (nincs 4K / csak előlapi kamera):** az S21 FE-n a böngésző Kamera fülén csak két „Előlapi · 3,8 mm” objektív
látszott, hátsó egy sem, ezért nem volt 4K (az előlapi kamera legfeljebb 1080p-t tud). Az app eddig szó nélkül kihagyta
azt a kamerát, amelynek az adatait nem tudta kiolvasni. 1.1.6-tól ezt kiírja (melyik kamerát listázta az Android, melyik
nem olvasható és miért), indulás után 2–60 s-ig, és ha az Android jelzi, hogy egy kamera elérhetővé vált, újra keres. Ha
megjön a hátsó kamera, átvált rá (kivéve, ha te választottad az előlapit). Van „Kamerák újrakeresése” gomb, és felbontás- és
kameraválasztó a telefon saját Beállítások paneljén is. **Hogy a hátsó kamera miért hiányzott, az még nem ismert.** A
következő képernyőkép a figyelmeztető kártyáról megmondja. Telefonon még nem futott.

Ami ténylegesen lefutott ebben a környezetben: mindkét APK debug buildje; Android Lint (0 hiba);
JVM unit tesztek (1.1.6: core 93, remote 11, obs 3, app 13, gimbal 4, streaming 2 – mind zöld); webes unit tesztek (7/7);
Playwright smoke teszt a valódi szerverrel (párosítás PIN-nel, iPhone 13 fekvő és iPad Pro nézet, minden beállításfül,
monitor/hálózati/óra oldal, OBS-vevő WebSocket, rossz OBS-kulcs → 403, token nélkül → 401), OBS nélküli build.
**Valódi hardveren eddig** (Galaxy S21 FE, Android 15, Osmo Mobile SE): a Lumaia Remote 1.0.0 elindult, az előnézet
torzult (ezt javítja az 1.1.0); a gimbal-diagnosztika 2026-12-18-án sikeres volt (🟢 sorok lent).
A fő app gimbal-vezérlése, a Safari-vezérlés, az OBS és a stream valódi hálózaton még nincs igazolva.

## Architektúra és biztonság

| Funkció | Állapot | Megjegyzés |
|---|---|---|
| Moduláris felépítés, OBS elhagyható | ✅ | `-Plumaia.withObs=false` build: nincs OBS kód az APK-ban, minden más fordul |
| Rendszer működése OBS és laptop nélkül | ✅ / 🟡 | architektúra igazolt; telefonon nem futott |
| Véletlen 6 jegyű PIN, QR-párosítás (külön vezérlő / néző kód) | ✅ | a QR-t a teszt a kirajzolt képernyőképből visszaolvassa; első indításkor automatikusan feljön; cím másolása, új kódok, Wi-Fi / hotspot cím választása |
| Munkamenet-token (csak hash tárolva), visszavonás, kódcsere | ✅ | |
| Brute-force védelem (IP-nként 5 hiba → zárolás, globális limit) | ✅ | |
| Egy aktív vezérlő, jóváhagyásos átadás, csak-néző jog | ✅ | |
| Vészleállító minden párosított eszközről | ✅ / 🟡 | szerveroldal tesztelt |
| Nincs nyilvános internetes szolgáltatás, nincs felhő | ✅ | csak helyi HTTP; CSP, no-referrer |
| Automatikus IP-felismerés, hotspot/2,4 GHz/gyenge jel jelzés | 🟡 | |
| Kliens-izoláció felismerése | 🟡 | heurisztika: 2 perc után figyelmeztetés, ha senki nem csatlakozott; böngészős hálózati teszt |

## Kamera és felvétel

| Funkció | Állapot | Megjegyzés |
|---|---|---|
| Képességek dinamikus lekérdezése, nem támogatott opciók letiltása | 🟡 | |
| Objektívválasztás (hátsó/elülső/fizikai) | 🟡 | felvétel közben zárolva; a hátsó kamera az alapértelmezett |
| Hiányzó kamera felismerése, újrakeresés (1.1.6) | ✅ / 🟡 | ha az Android nem ad hátsó kamerát: figyelmeztetés a telefonon és a böngészőben (listázott azonosítók, olvashatatlan kamerák okkal), automatikus újrakeresés 2–60 s-ig és a kamera elérhetővé válásakor, kézi „Kamerák újrakeresése”; ha megjön, átvált a hátsóra, a te választásodat nem írja felül. A döntési logika unit tesztelt, a böngészős kártya Playwrighttal ellenőrzött; telefonon még nem futott. **A hiány oka az S21 FE-n még ismeretlen** |
| Felbontás- és kameraválasztó a telefonon (Beállítások → Felvétel) (1.1.6) | 🟡 | ugyanazok a parancsok, mint a böngészőben; a választás megmarad. A 4K csak a hátsó fő kamerával jelenik meg, ha a kamera kínálja |
| Optikai/digitális zoom, sima zoom, joystickos zoom | 🟡 | `CONTROL_ZOOM_RATIO` vagy crop |
| Lencseválasztó a böngészőben (pl. 0.5× / 1× / 3× + Elöl) | 🟡 | 1.1.4; a gombok a telefon valós kamera-adataiból jönnek (fizikai lencsék látószöge, ill. 1 alatti zoomtartomány = ultraszéles). Ami nincs, nem jelenik meg. S21 FE-n még nem ellenőrizve |
| Koppintásos fókusz, kézi fókusz, AF-zár | 🟡 | |
| EV, ISO/záridő (kézi expozíció), AE-zár | 🟡 | |
| Fehéregyensúly módok, AWB-zár | 🟡 | |
| Kézi fehéregyensúly (Kelvin) | 🧪 | közelítő Kelvin→RGB erősítés |
| Stabilizálás, OIS, zseblámpa | 🟡 | |
| Helyi felvétel 4K/1080p/720p, 24/25/30/60 fps, H.264/HEVC, bitráta | 🟡 | MediaCodec + MP4, `Filmek/LumaiaRemote` |
| Felvétel folytatódik Wi-Fi-kiesés alatt | 🟡 | a felvétel útja független a hálózattól |
| Fotó (felvétel közben is) | 🟡 | `Képek/LumaiaRemote` |
| HQ helyi felvétel + kisebb stream egyszerre | 🟡 | |
| HDR videofelvétel | ❌ | profilok csak listázva |
| Mikrofonválasztás, forrás (camcorder/mic/unprocessed), hangszintmérő | 🟡 | |
| Hangfigyelés a vezérlőn (stream hang) | 🧪 | közös mikrofonhang becsatolása a WebRTC-be |
| Felvételi idő, tárhely, hátralévő percek, akku, hőmérséklet, hőállapot | 🟡 | |
| Telefon akku % + becsült hátralévő idő a böngészőben | 🟡 | 1.1.4; a mért fogyásból (pár perc mérés után), előtte az áramfelvételből, ha a telefon hihető adatot ad; töltés közben az Android saját „feltöltésig” becslése. Nincs adat → nem mutat számot |
| Gimbal akku % + becsült idő a böngészőben | 🟡 | 1.1.4; a gimbal által küldött szintből (OM SE-n 92 %-ot olvasott ki), az idő a mért fogyásból, kb. 10+ perc után |
| Képernyő ébren tartása, sötét mód | 🟡 | |
| Kamerabeállítások mentése/visszaállítása | 🟡 | automatikus, indításkor visszatölt |
| Torzításmentes előnézet (1.1.0 javítás) | ✅ / 🟡 | Ok: a Camera2 a SurfaceTexture transzformációjába beleteszi a szenzor-forgatást, mi pedig még egyszer forgattunk → 90°-kal elforgatott, megnyúlt kép (előnézet és stream). Most ezt visszacsináljuk, ahogy a WebRTC saját kamerakódja is. A képarány-, forgatás- és FIT/FILL-matek unit-tesztelt; a telefonon még nem futott – ellenőrzés: *Beállítások → Kijelző* sor |
| FIT / FILL előnézet, dupla koppintás | ✅ / 🟡 | a nézet pontosan a képkocka arányára méreteződik, hardveres skálázás kikapcsolva; felvételt és streamet nem érinti |
| Kijelző-forgatás 0/90/180/270° | ✅ / 🟡 | előnézet a kijelzőhöz, stream a fizikai tájoláshoz igazodik; 180°-os fordulást is követ |
| Új kamerafelület (felső/alsó sáv, eszköztárak, panelek) | ✅ / 🟡 | 10 kijelző-konfigurációban (S21 FE 2400×1080, kijelzőnagyítás, 130% betű, álló/fekvő) automatikus teszt: nincs kilógás, átfedés, levágott felirat; minden gomb koppintásra reagál |

## Stream

| Funkció | Állapot | Megjegyzés |
|---|---|---|
| WebRTC, H.264 előnyben, hardveres kódolás | 🟡 | |
| Profilok: PERFORMANCE 720p30 / BALANCED 1080p30 / QUALITY 1080p60 | ✅ / 🟡 | profilparaméterek unit tesztelve |
| Állítható max. bitráta 1–25 Mbit/s, adaptív bitráta (WebRTC + veszteség alapú visszafogás) | 🟡 | |
| Hálózati minőség / késés / csomagvesztés / FPS kijelzés | 🟡 | becsült késés + mérési eszköz |
| < 150–200 ms késés | 🟡 | **mérhető, nem garantált** – mérési eljárás a hálózati teszt doksiban |
| Automatikus újracsatlakozás | 🟡 | |
| Vezérlés előnyben a videóval szemben | 🟡 | külön, nem megbízható DataChannel a joysticknak, DSCP, hálózati prioritás |
| Digitális PTZ (csak a streamen, a felvételt nem érinti) | ✅ / 🟡 | geometria unit tesztelve |
| SRT / RTSP / NDI | ❌ | |

## Vezérlők

| Funkció | Állapot | Megjegyzés |
|---|---|---|
| iPhone fekvő elrendezés (joystick, felvétel, zoom, fókusz, presetek, sebesség) | ✅ / 🟡 | Chromium-emulációban elrendezés-teszt (iPhone SE/13/15 Pro Max), valódi Safarin nem |
| iPad dashboard, billentyűparancsok | ✅ / 🟡 | |
| Laptop (Chrome/Edge), gamepad | 🟡 | |
| Több vezérlő egyszerre (1 aktív + nézők) | ✅ | szerver integrációs teszt |
| Rács, biztonsági keret, hisztogram, fókuszkiemelés, teljes képernyő, vezérlők elrejtése | 🟡 | böngészőben számolva |
| Magyar + angol felület | ✅ | kulcs-paritás és hiányzó kulcs teszt |
| Stop háttérbe kerüléskor / fókuszvesztéskor / lecsatlakozáskor | ✅ / 🟡 | szerver- és motorlogika tesztelve |

## Gimbal

| Funkció | Állapot | Megjegyzés |
|---|---|---|
| Gimbal keresés és automatikus csatlakozás (megjegyzett vagy FFF0-t hirdető eszköz), a webes vezérlőről is | ✅ / 🟡 | választó logika unit tesztelve a valódi szkenadatokkal; a fő appban hardveren még nem futott |
| Bluetooth diagnosztikai APK (keresés, GATT, értékelés, napló export) | 🟢 | OM SE-n futott 2026-12-18: FFF0/FFF4/FFF5 megvan, 4093 keret, 0 CRC-hiba, gimbal akku kiolvasva (92 %) |
| Csak-olvasó kapu: élesítésig egyetlen parancskeret sem megy a gimbalnak; ARM csak érvényes CRC-jű keretek után | ✅ / 🟢 | unit tesztelve (`WriteGateTest`); valódi gimbalon élesítés előtt 0 mozgáskeret ment ki, a 4 stop-kérést a kapu visszatartotta |
| Dokumentált motorparancsok tesztje a diagnosztikában | 🟢 / 🧪 | sebességparancs (set 0x04, id 0x0C) mozgatta a gimbalt; nem hivatalos protokoll |
| Motorvezérlés OM SE-n | 🟢 / 🧪 | a diagnosztikában igazolva (2026-12-18): yaw +30 °/s jó irányba mozgott (rögzített megfigyelés), a többi irányra külön megfigyelés nincs; a sebesség-skála (10 egység/°/s) nincs lemérve; a fő appból még nem tesztelt |
| Analóg joystick, változtatható sebesség, érzékenység, expo, holtjáték, invertálás | ✅ / 🧪 | logika unit tesztelve; a valós mozgás kísérleti |
| Sima gyorsítás/lassítás, határok, watchdog, vészleállító, elakadás-érzékelés | ✅ / 🧪 | unit tesztelve |
| Mért pozíció a telefon forgásérzékelőjéből (game rotation vector: giroszkóp + gyorsulásmérő, mágnes nélkül) | ✅ / 🟡 | 1.1.5-től; a matek (kamera iránya, billentés, horizont fekvő és álló rögzítésnél) unit tesztelve; a billentés és a horizont a gravitációhoz abszolút, a pásztázás a beállított középhez relatív (hosszú idő alatt pár fokot elmászhat → „Itt a közép”); valódi telefonon még nem futott |
| Automatikus kalibrálás (tengelyenként lassú oda-vissza sebességimpulzus, a telefon méri az irányt, a valódi sebességet és a késést) | ✅ / 🧪 | 1.1.5-től; szimulált gimbalon unit tesztelve (fordított irány, 0,5–2,2× sebesség, 100–260 ms késés, szenzorzaj; nem reagáló, túl gyors, rossz tengelyt mozgató, mozgatott gimbal → biztonságos leállás); a valódi OM SE-n még **nem** futott |
| Középre, presetek 1–8 sima átmenettel, A-B mozgás, szekvenciák | ✅ / 🧪 | 1.1.5-től zárt szabályozás: csak a (diagnosztikában igazolt) sebességparancs + a telefon mért pozíciója, utána beállás fél fokon belülre; kalibrálás nélkül nem indul; szimulációban 0,5°-on belül ér célba; rossz irány → azonnali leállás („wrong_direction”); a gimbal saját, nem ellenőrzött abszolút szögparancsát **nem** használja (1.1.4-ig ezt használta – ezért nem működött jól); hardveren még nem tesztelt |
| Lassú panoráma | ✅ / 🧪 | sebességparancs; a határokat a mért pozíció adja |
| Horizont vízszintezése (roll) | ✅ / 🧪 | 1.1.5-től: ha a dőléstengely reagált a kalibráláskor, roll-sebességgel a telefon gravitációérzékelője szerint 0°-ra áll (±0,5° lépés is mért); különben a régi relatív roll parancs (nem ellenőrzött) |
| Szögvisszajelzés | 🧪 | csak a tulajdonos ellenőrzése után; a Diag 1.0.0 a tengelyeket felcserélt címkével mutatta (yaw/pitch/roll), 1.0.1-ben javítva – az ellenőrzést 1.0.1-gyel kell elvégezni |
| Portré/fekvő váltás a gimbalon | ⛔ | nincs dokumentált parancs |
| Gyári ActiveTrack / gesztusvezérlés távolról | ⛔ | |
| Szimulált mozgás valódi motor helyett | – | szándékosan **nincs**; motor nélkül a joystick csak a jelzett digitális PTZ-t mozgatja |

## Tracking és automatizálás

| Funkció | Állapot | Megjegyzés |
|---|---|---|
| Személy/arc detektálás az eszközön (MediaPipe) | 🟡 | modellek az APK-ban, internet nélkül; 1.1.4-től ~15 detektálás/s, 640 px-es elemző kép, a konverzió külön szálon |
| Távoli alany: detektálás az alany körüli kivágáson (ROI) | 🟡 | 1.1.4; a beépített modellel PC-n mérve: a képmagasság 10 %-ánál kisebb embert a teljes képen 0 %-ban, kivágással 100 %-ban találta meg (7 %-nál is); telefonon még nem mérve |
| Koppintásos kijelölés, újra-befogás, harmadolás, érzékenység | ✅ / 🟡 | 1.1.4: simított dobozok, színalapú azonosítás (keresztező emberek nem cserélődnek), elvesztés után csak hasonló kinézetű alanyt fog be újra, a mellette álló embert nem; unit tesztelve |
| Digitális követés (stream-kivágás, egyértelműen jelölve) | 🟡 | 1.1.4: tartási zóna + csillapított, gyorsulás-korlátos mozgás, mozgásirányba előretartás. Szimulációban (zajos detektálás, 10 % kimaradás) álló alanynál a kép ide-oda billegése ~0-ra esett, a legnagyobb gyorsulás 6,5× kisebb; telefonon még nem tesztelve |
| Követési állapot a böngészőben (rögzítve / keresés / elveszett) | 🟡 | 1.1.4, a videó tetején |
| Fizikai követés (gimbal motor) | 🧪 | csak ellenőrzött, élesített gimballal; 1.1.4: tartási zóna és késleltetés-kompenzáció, hardveren nem tesztelve |
| Mozgásérzékelés, mozgásra felvétel | 🟡 | |
| Timelapse | 🟡 | időközös fotósorozat (nem videó-timelapse) |
| Bluetooth gamepad | 🟡 | a böngésző Gamepad API-ján (laptop/iPad) |

## OBS (opcionális modul)

| Funkció | Állapot | Megjegyzés |
|---|---|---|
| Tiszta Browser Source oldal kulccsal | ✅ / 🟡 | kulcs- és jogosultság-tesztek; valódi OBS-ben nem futott |
| Hang, hangkésleltetés, kitöltés, jelvesztés kezelése, újracsatlakozás | 🟡 | |
| Független a vezérlőktől (Safari háttérbe kerülése nem állítja le) | 🟡 | külön munkamenet |
| SRT / RTSP | ❌ | |

## Szállítmányok

| Elem | Állapot |
|---|---|
| Android Studio projekt, forráskód | ✅ |
| Debug APK-k (`Lumaia-Remote-vX.Y.Z.apk`, `Lumaia-Diagnostics-vX.Y.Z.apk`) | ✅ lefordítva (arm64) |
| Állandó aláíró kulcs (frissítés törlés nélkül) | ✅ build-konfig + kiadási tanúsítvány-ellenőrzés; a kulcs repón kívül (`signing/README.md`) |
| Webes vezérlő, OBS-vevő | ✅ |
| Windows egykattintásos build (`build.bat` / `build.ps1`) | ✅ szintaxis-ellenőrizve (PowerShell 7 parser); Windowson nem futott |
| Magyar telepítési, OBS, hibaelhárítási útmutató, kompatibilitási jelentés, hálózati és 35 m-es teszteljárás | ✅ |
| Automatikus tesztek | ✅ |
