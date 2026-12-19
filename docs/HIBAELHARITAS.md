# Hibaelhárítás

Először mindig nézd meg a telefon felső sávját (cím, kliensek száma, vezérlő) és az alul megjelenő
figyelmeztetéseket. A vezérlőben a *Beállítások → Funkcióállapot* megmutatja, mi érhető el az adott eszközön.

## 1. A cím nem nyílik meg

1. **Ugyanazon a hálózaton vagytok?** A telefon által kiírt cím első három száma egyezzen a laptop/iPhone címével
   (pl. `192.168.137.x`). iPhone: *Beállítások → Wi-Fi → (i)*; Windows: `ipconfig`.
2. **Kliens-izoláció (AP isolation / vendéghálózat):** sok router és nyilvános hotspot tiltja, hogy a kliensek egymást elérjék.
   Jele: mindkét eszköz kap IP-t, interneteznek, de egymást nem érik el. Teendő:
   - routeren kapcsold ki a „AP isolation / Client isolation / Vendéghálózat elkülönítése” opciót, vagy ne a vendéghálózatot használd;
   - vagy használj **Windows mobil hotspotot** / a **telefon saját hotspotját** – ezeknél nincs izoláció.
   - Ellenőrzés laptopon: `ping 192.168.x.y` (a telefon címe). Ha nincs válasz, de a router felé van, izoláció valószínű.
     (Samsung néha nem válaszol pingre – ilyenkor a böngészős `http://IP:8080/api/ping` a mérvadó.)
   - A telefon 2 perc után figyelmeztet, ha még egy kliens sem csatlakozott.
3. **Windows tűzfal:** a laptop csak kliens, bejövő kapcsolat nem kell; de ha a laptop a hotspot, a „Nyilvános” hálózati profil
   egyes vírusirtóknál blokkolhatja a hotspot-kliensek forgalmát → állítsd a profilt „Magán”-ra.
4. **Port:** ha a 8080 foglalt volt, a telefon 8081–8090 portot használ – mindig a kiírt címet használd.
5. **Mobilnet:** ha a telefon Wi-Fi nélkül mobilneten van, a cím nem lesz elérhető (szándékosan nincs nyilvános internetes elérés).

## 2. Párosítás

| Hiba | Megoldás |
|---|---|
| „Túl sok hibás próbálkozás” | várj a kiírt ideig (IP-nként 5 hiba után zárolás) |
| QR beolvasása után „érvénytelen” | a kódokat lecserélték; nyisd meg újra a párosítást (**QR** gomb a felső sávban) |
| Safari minden alkalommal újra párosít | ne privát böngészést használj; a főképernyőre tett ikon saját tárhelyet kap – onnan párosíts |
| „Ez az eszköz már párosítva van” | nyisd meg a `/control` oldalt, vagy *Párosítás törlése* |

## 3. Kép / stream

| Tünet | Ok és teendő |
|---|---|
| fekete kép, „Kamera indítása…” sokáig | másik app használja a kamerát → zárd be; telefon újraindítása |
| „A stream nem elérhető” | a WebRTC nem indult el ezen az eszközön – felvétel és vezérlés ettől működik; küldd el a logot (adb logcat `LumaiaRtc`) |
| akadozás, nagy késés | 5 GHz; közelebb a routerhez/laptophoz; vezérlőben *Stream → profil: PERFORMANCE*; max. bitráta csökkentése |
| „Stream munkamenet-limit” | max. 4 egyidejű videós néző (OBS-sel együtt) – zárj be egyet |
| iPhone-on nincs hang | a Safari a hangot csak érintés után engedi: koppints a videóra / hangszóró ikonra |
| a kép elfordul a gimbal döntésénél | *Beállítások → Kép tájolása → Fekvő* (rögzített tájolás) |

A vezérlő *Stream* fülén látod: felbontás, FPS, bitráta, RTT, csomagvesztés, jitter, a becsült késést és hogy mi korlátoz
(sávszélesség / CPU). Valódi késés mérése: [HALOZATI_TESZT.md](HALOZATI_TESZT.md#3-valódi-késés-glass-to-glass).

## 4. Felvétel

- A felvétel a telefonon készül (`Filmek/LumaiaRemote`), a hálózattól **független**: Wi-Fi-kiesés alatt is folytatódik.
- „Kevés a tárhely” → a becsült hátralévő percek alapján; töröld/mentsd ki a régi felvételeket.
- 4K60 nem minden objektívvel támogatott; a felület csak az eszköz által ténylegesen kínált értékeket mutatja.
- **Nincs 4K a felbontások között.** Nézd meg, melyik kamera az aktív (böngészőben Kamera fül → Objektív, vagy a telefonon
  Beállítások → Felvétel). Az előlapi kamera legfeljebb 1080p-t tud, 4K a hátsó **Fő** kamerával van. Ha a listában csak
  előlapi kamera(k) van(nak), az app kiírja: „Nem található hátsó kamera”, és azt is, hogy az Android mely kamerákat adta
  és melyiket nem tudta kiolvasni. Teendő:
  1. Zárd be a Samsung Kamera appot és minden más kamerás appot, majd nyomd meg a **Kamerák újrakeresése** gombot.
  2. Ha így sem jön elő, indítsd újra a telefont.
  3. Ha a Samsung Kamera appban sem működik a hátsó kamera, akkor hardver- vagy rendszerhiba van, az app ezen nem tud segíteni.
  4. Ha a Samsung Kamera appban működik, de a Lumaia továbbra sem látja, küldj képernyőképet a figyelmeztető kártyáról
     (a kameraazonosítókkal és a hibaüzenettel).
- A felbontás választása megmarad: elég egyszer beállítani (böngészőből vagy a telefonon), utána a telefon piros gombja is
  ezzel vesz fel.
- Felvétel közben objektív, felbontás, FPS, kodek és bitráta nem váltható (szándékosan zárolva).
- Ha a felvétel hibával áll le, a `RecordingState.lastError` mezőt a vezérlő kiírja; a félbemaradt fájl törlődik, ha nem került bele képkocka.

## 5. Gimbal

**Először mindig a diagnosztikai APK:** [GIMBAL_DIAGNOSZTIKA.md](GIMBAL_DIAGNOSZTIKA.md).

| Tünet | Teendő |
|---|---|
| nem találja a keresés | gimbal bekapcsolva (telefon befogva, kar kinyitva); **DJI Mimo bezárva** (a háttérből is!); Bluetooth be; „Közeli eszközök” engedély |
| csatlakozik, de „protocol_not_found” | az OM SE ezen a firmware-en nem a dokumentált szolgáltatást (FFF0/FFF4/FFF5) kínálja → a motorvezérlés nem lehetséges; a rendszer passzív marad. Küldd el a diagnosztikai riportot. |
| ARM nem engedélyezhető | nincs kapcsolat, vagy STOP/hiba aktív → *STOP feloldása*, majd ARM |
| túl gyors / túl lassú / fordított mozgás | *Gimbal → Automatikus kalibrálás* (élesítve, állványon, ne nyúlj hozzá). A kézi *Hangolás* csúszka módosítása törli a kalibrálást. |
| „Előbb kalibráld a gimbalt” a Középre / pozíció gombra | a Középre, a pozíciók és a sorozatok 1.1.5-től csak kalibrálás után indulnak (a telefon mért helyzete alapján állnak be) |
| a kalibrálás „a kamera nem állt meg” hibával leáll | valaki fogja/mozgatja, vagy kézben van; tedd állványra vagy stabil felületre |
| a kalibrálás „a parancs másik tengelyt mozgatott” / „nem mozdult” | küldd el a kártya képernyőképét; a pozicionálás addig nem indul (a joystick működik) |
| „Rossz irányba mozdult – leállítva” | a zárt szabályozás észrevette, hogy a gimbal a céltól távolodik, és megállt. STOP feloldása → ARM → kalibráld újra. Ha ismétlődik, küldd el, mikor történt. |
| a Középre lassan elcsúszik (pár fok / sok perc) | a telefon pásztázás-érzékelése giroszkópos, hosszú idő alatt kicsit elmászhat → állítsd vissza kézzel, és *Itt a közép* |
| „feedback_lost”, „stall”, „link_unstable” hiba | a rendszer biztonsági okból leállított. Ellenőrizd a gimbalt (akku, mechanika). Ismert időszakos hardverhiba esetén a szoftver nem tudja megjavítani – ilyenkor ne használd motoros módban. |
| a gimbal saját gombjai után eltérő pozíció | a pozíciót 1.1.5-től a telefon méri, így ez követi a valóságot; ha a „közép” irányát akarod áthelyezni → *Itt a közép* |

A motorok azonnal megállnak: joystick elengedésekor, ha a vezérlő oldal háttérbe kerül / fókuszt veszít / lecsatlakozik,
ha 300 ms-ig nem jön joystick-adat (watchdog), STOP-ra, és kapcsolatvesztéskor.

## 6. Melegedés, akku

- Melegedésnél (Android hőállapot „súlyos”) a stream bitrátája automatikusan 3 Mbit/s-ra, kritikusnál 1,5 Mbit/s-ra csökken,
  és a tracking szünetel. A felvétel nem áll le. Kikapcsolható: *Beállítások → Melegedésnél automatikus stream-csökkentés*.
- Tippek: tok le, árnyék, ventilátor; QUALITY (1080p60) helyett BALANCED; képernyő **sötét módban** (kevesebb hő és fogyasztás).
- Hosszú műsorhoz töltő kell; a S21 FE töltés közben jobban melegszik – PD töltő, jó szellőzés.

## 7. Naplók gyűjtése (fejlesztőnek)

```bash
adb logcat -s LumaiaSystem LumaiaRtc LumaiaTracking LumaiaBle LumaiaRecorder LumaiaCamera AndroidRuntime
```
A diagnosztikai APK riportja (*Napló megosztása / mentése*) a `Letöltések/LumaiaRemote` mappába kerül.
