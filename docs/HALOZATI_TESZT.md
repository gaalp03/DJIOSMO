# Hálózati tesztelési eljárás és 35 m-es valós teszt

A < 150–200 ms-os késés és a 35 m-es hatótáv **cél, nem garancia** – a környezettől (falak, zsúfolt 2,4/5 GHz sáv,
emberek, router/hotspot minősége) függ. Ez az eljárás méri, hogy a te helyszíneden mit tud a rendszer.

## 1. Eszközök

- Telefon a Lumaia Remote-tal (töltőn), gimbal nélkül vagy gimballal.
- Laptop vagy iPad/iPhone böngészővel: `http://TELEFON-IP:8080/tools/network` (párosítás után).
- Mérőszalag vagy lépésszámolás; jegyzet a helyszínről (falak, ajtók).
- Második eszköz az órához (lásd 3. pont): `http://TELEFON-IP:8080/tools/clock`.

## 2. Gyors hálózati teszt (`/tools/network`)

| Mérés | Mit mér | Jó érték |
|---|---|---|
| Vezérlés késleltetése | WebSocket oda-vissza idő (10 ping/s): min/átlag/p95/max, elveszett | p95 < 50 ms kiváló, < 150 ms használható |
| Átviteli sebesség | HTTP letöltés/feltöltés a telefonról/telefonra | > 20 Mbit/s (QUALITY), > 8 (BALANCED), > 4 (PERFORMANCE) |
| Videó stream | a kiválasztott profil valós FPS-e, bitrátája, csomagvesztése, becsült késése | veszteség < 1 %, FPS a profil szerinti |
| Értékelés | **Kiváló** (p95 ≤ 50 ms, veszteség ≤ 1 %, FPS ≥ 25) / **Használható** / **Gyenge** (p95 > 150 ms vagy veszteség > 5 % vagy FPS < 15) | |

Minden mérési pontnál: írd be a helyet (pl. „20 m, folyosó, 1 fal”) → **Minta rögzítése**. A minták a böngészőben maradnak;
a végén **Eredmények másolása** → JSON a vágólapra (táblázatba illeszthető).

## 3. Valódi késés (glass-to-glass)

A becsült késés csak becslés. Valódi mérés:
1. Egy második eszközön nyisd meg a `/tools/clock` oldalt (ezredmásodperces óra) – vagy bármilyen stopperórát.
2. Irányítsd rá a telefon kameráját.
3. A vezérlő eszközt tedd az óra mellé, és fotózd le egyszerre mindkettőt (harmadik telefonnal, vagy képernyőfotó, ha mindkettő ugyanazon a laptopon van).
4. Késés = az óra valós értéke − a streamben látott érték. Végezz 5 mérést, vedd a mediánt.

Profilonként mérd: PERFORMANCE, BALANCED, QUALITY. Tipikus elvárás helyi 5 GHz Wi-Fi-n: 100–200 ms (nem garantált).

## 4. A 35 m-es valós teszt

**Előkészítés**
- Hálózat: a ténylegesen használni kívánt (router / Windows hotspot / telefon hotspot), 5 GHz ha lehet.
- A telefon (kamera) a végleges helyén, töltőn; a felvétel **fut** (ellenőrizzük, hogy a hálózat nem zavarja).
- Vezérlő: iPhone (Safari, főképernyő-ikonról), OBS esetén a laptop is.
- Profil kezdetben BALANCED, max. bitráta 8 Mbit/s.

**Mérési pontok:** 1 m, 5 m, 10 m, 15 m, 20 m, 25 m, 30 m, 35 m, (40 m) – rálátással és fal mögött is, ha a helyszín ilyen.

**Minden ponton (kb. 60 s):**
1. `/tools/network` → *Mérés indítása* (késés + átvitel), majd *Videó teszt* a használt profillal → *Minta rögzítése*.
2. Vezérlőn: joystick finom mozgatása 10 s-ig (gimballal: figyeld, hogy elengedéskor azonnal megáll-e).
3. Zoom fel-le, egy fotó, felvétel indítás/leállítás.
4. Jegyezd fel: akadt-e a kép, volt-e szétesés, mennyi volt a vezérlő *Stream* fülén a veszteség és az RTT.

**Terheléses próba (zsúfolt környezet):** a 35 m-es ponton kapcsolj be egy második nézőt (iPad `/monitor`) és az OBS-t is;
ismételd meg a mérést.

**Kiesés próba:** a 35 m-es pontról menj tovább, amíg a kapcsolat megszakad, majd vissza:
- a vezérlő jelezze a kapcsolatvesztést, a gimbal álljon meg (watchdog);
- visszaérve a vezérlő és az OBS magától csatlakozzon újra;
- a telefon felvétele ne szakadjon meg (utólag ellenőrizd a fájlt).

**Elfogadási szempontok (javaslat)**

| Szempont | Cél |
|---|---|
| Vezérlés p95 késés 35 m-en | < 150 ms |
| Videó veszteség 35 m-en | < 2 % a választott profillal |
| Joystick elengedés → megállás | azonnal; kapcsolatvesztésnél ≤ 0,3–0,6 s |
| Újracsatlakozás visszatéréskor | < 10 s, kézi beavatkozás nélkül |
| Felvétel | folyamatos, hibátlan fájl a teszt végén |

Ha 35 m-en nem teljesül: PERFORMANCE profil, alacsonyabb max. bitráta, 5 GHz, router magasabbra/középre, laptop-hotspot
helyett router, vagy a laptop (hotspot) közelebb a telefonhoz (a vezérlő iPhone a laptoptól is lehet messzebb).

## 5. Jegyzőkönyv sablon

| Pont | Helyszín / akadály | RTT átl. / p95 | Elveszett | Le / Fel Mbit/s | Videó FPS | Veszteség % | Becsült késés | Valós késés | Megjegyzés |
|---|---|---|---|---|---|---|---|---|---|
| 1 m | | | | | | | | | |
| 10 m | | | | | | | | | |
| 20 m | | | | | | | | | |
| 35 m | | | | | | | | | |
