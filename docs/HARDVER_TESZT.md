# Hardverteszt lépésről lépésre

**Samsung Galaxy S21 FE + DJI Osmo Mobile SE (+ iPhone / iPad / laptop)**

Fordítani semmit nem kell: a két APK a GitHub Release-ből tölthető le közvetlenül a telefonra.
Az egész kb. 45–60 perc. A sorrend fontos: először **csak olvasó** Bluetooth teszt, motor csak utána.

| Fájl | Mire való | Közvetlen letöltés |
|---|---|---|
| `Lumaia-Diagnostics-v1.0.1.apk` (~27 MB) | gimbal Bluetooth vizsgálat, csak olvasás → kísérleti motorteszt | [letöltés](https://github.com/gaalp03/DJIOSMO/releases/download/v1.1.5-hwtest.7/Lumaia-Diagnostics-v1.0.1.apk) |
| `Lumaia-Remote-v1.1.5.apk` (~71 MB) | a fő app: kamera, felvétel, stream, távirányítás, gimbal | [letöltés](https://github.com/gaalp03/DJIOSMO/releases/download/v1.1.5-hwtest.7/Lumaia-Remote-v1.1.5.apk) |

Release oldal: <https://github.com/gaalp03/DJIOSMO/releases/tag/v1.1.5-hwtest.7>

**Ha a linkek még 404-et adnak**, a Release még nem készült el. A Release-t a repó saját GitHub Actions workflow-ja készíti el (fordítás a GitHub szerverén, nálad semmi):

1. Nyisd meg: <https://github.com/gaalp03/DJIOSMO/actions/workflows/release-apks.yml>
   (mobilon, ha nem látszik a gomb: böngésző menü → *Asztali nézet*).
2. **Run workflow** → a tag maradhat `v1.1.5-hwtest.7` → **Run workflow**.
3. Kb. 10–15 perc múlva a fenti linkek élnek. Ha a link még 404-et ad, a workflow még fut vagy nem indult el.

---

## 0. Előkészület (5 perc)

1. Telefon legalább 50 %-on, gimbal feltöltve.
2. Ha a gimbalt még soha nem használtad a DJI Mimo-val, előbb ott kapcsold össze egyszer (a DJI gimbalok első használatkor aktiválást kérhetnek).
3. **A DJI Mimo-t zárd be teljesen:** *Beállítások → Alkalmazások → DJI Mimo → Kényszerített leállítás*.
   Egyszerre csak egy app csatlakozhat a gimbalhoz.
4. Telefon a gimbalon, kiegyensúlyozva; a gimbal asztalon / állványon áll, körülötte nincs kábel, tárgy, kéz.
5. **Az ismert, időszakos hardverhiba miatt:** jegyezd meg, hol a gimbal bekapcsoló gombja. Ha bármi furcsát csinál,
   a gimbal kikapcsolása a végső vészleállító – ez minden szoftveren kívül működik.

## 1. Letöltés a telefonra (2 perc)

1. A telefonon nyisd meg ezt az oldalt vagy a Release oldalt (Samsung Internet vagy Chrome).
2. Koppints a két letöltés linkre.
3. Ha a böngésző figyelmeztet („a fájl ártalmas lehet”): *Letöltés mégis*. Ez minden Play Áruházon kívüli APK-nál megjelenik.

## 2. Telepítés (3 perc)

1. Nyisd meg a letöltött APK-t (értesítés vagy *Saját fájlok → Letöltések*).
2. „Biztonsági okokból… ismeretlen alkalmazások” → *Beállítások* → **Engedélyezés ebből a forrásból** be → vissza → *Telepítés*.
3. Ha a telefon azt írja, hogy az **Automatikus blokkoló** tiltja: *Beállítások → Biztonság és adatvédelem → Automatikus blokkoló* → ki.
   A teszt után visszakapcsolhatod.
4. Ha a **Play Protect** szól („ismeretlen alkalmazás”): *További részletek → Telepítés mindenképp*.
5. Ugyanez a másik APK-val.

> Ezek teszt (debug) buildek. A fájlnév mindig tartalmazza a verziót (pl. `Lumaia-Remote-v1.1.5.apk`).
> Az új verziót egyszerűen telepítsd rá a régire, nem kell törölni: a beállítások és a párosítások megmaradnak.
> Minden kiadás ugyanazzal a kulccsal van aláírva (`signing/README.md`). Ha mégis „ütközik / nincs telepítve”
> hibát kapsz, az APK nem innen, hanem más kulccsal készült: csak ilyenkor töröld a régit (a párosítás is elvész).

---

## 3. A. teszt – Bluetooth, CSAK OLVASÁS (Lumaia Gimbal Diag)

**Ebben a lépésben a gimbal egyetlen parancsot sem kap.** Az app élesítésig csak hallgat; az egyetlen írás a szabványos
Bluetooth értesítés-feliratkozás (CCCD), ami nem gimbal parancs. A motorteszt gombjai ilyenkor meg sem jelennek.

1. Kapcsold be a gimbalt. Nyisd meg a **Lumaia Gimbal Diag** appot.
2. *Engedély megadása* → **Közeli eszközök: Engedélyezés**. Az „Állapot” sor: *Bluetooth kész*.
3. **1. Keresés** → *Keresés indítása*. Az Osmo a lista tetején jelenik meg „valószínű Osmo” jelöléssel → *Csatlakozás*.
4. **2. Kapcsolat és szolgáltatások** – várj 10–20 másodpercet, aztán **készíts képernyőképet** erről a részről. Ezeket figyeld:
   - *Kapcsolat:* csatlakozva
   - *Protokoll értékelés* szövege (lásd a táblázatot lent)
   - *Értesítések: … (CRC jó: X, hibás: Y)*
   - *Gimbal akku: …%* (ha megjelenik, és egyezik a valósággal, az jó jel)
   - **Gimbalnak küldött parancskeretek: 0** ← itt mindenképp 0-nak kell állnia
5. **3. Szögvisszajelzés:** fordítsd el lassan a markolatot, vagy mozgasd a gimbalt a saját joystickjával.
   - ha a yaw / pitch / roll számok követik a mozgást → *A szögek követik a valós mozgást*
   - ha nem → *Nem egyeznek*
   - ha nincs adat → hagyd így, az is eredmény
6. **5. Napló és export** → *Mentés a Letöltésekbe* (`Letöltések/LumaiaRemote/lumaia-gimbal-….txt`).

### Mit jelent az eredmény?

| Amit látsz | Jelentése | Következő lépés |
|---|---|---|
| „Az FFF0 szolgáltatás NEM található” | az OM SE nem ezt a nyilvános protokollt használja → **motorvezérlés nem lehetséges** | B. tesztet kihagyod, C. teszt mehet, küldd el a riportot |
| „Az FFF0 megvan, de az FFF4 vagy FFF5 hiányzik” | részleges egyezés, motorvezérlés nem engedélyezett | mint fent |
| „jellemzők megvannak”, de *CRC jó* = 0 | a gimbal nem küld értelmezhető adatot | a motorteszt zárva marad, küldd el a riportot |
| „Érvényes CRC-jű DUML keretek érkeznek” | **a csak-olvasó teszt sikeres**, a keretezés egyezik | mehet a B. teszt |

---

## 4. B. teszt – motor (csak ha az A. teszt sikeres)

A motorteszt csak akkor nyílik meg, ha a „CRC jó” szám nagyobb mint 0. Kis sebességgel, rövid mozdulatokkal tesztelj.

1. Gimbal az asztalon, kéz el tőle. Görgess a **4. Kézi motorteszt** részhez.
2. Pipáld ki a három nyilatkozatot → **Élesítés**.
3. *Sebesség* csúszka: **5 °/s**.
4. Tartsd nyomva a **Jobbra** gombot kb. 1 másodpercig, aztán engedd el. Rögzítsd, mi történt:
   *Mozgott, jó irányba* / *Mozgott, rossz irányba* / *Nem mozdult* / *Hibás / rángatott*.
5. Ugyanez **Balra**, **Fel**, **Le**.
6. Ha nem mozdult: emeld a *Sebesség egység* csúszkát (pl. 10 → 20), és próbáld újra. Ha túl gyors: csökkentsd.
   Mérés: 10 °/s-on 3 s nyomva tartás ≈ 30° fordulás. Jegyezd fel a végső egység-értéket.
7. *Lépés* gombok: `yaw +5°` → kb. 5°-ot fordul? `pitch +5°` → kb. 5°-ot billen?
8. A végén **Hatástalanítás**, majd *Mentés a Letöltésekbe*.

**Biztonság:** a piros **STOP** mindig látható. Gombelengedéskor azonnal leáll, egyhuzamban max. 3 s-ig mozog.
Ha az app háttérbe kerül (hívás, képernyőzár), automatikusan leáll és hatástalanít.
Rángatás, zaj vagy magától induló mozgás esetén: **STOP**, szükség esetén **kapcsold ki a gimbalt**, és rögzítsd: *Hibás / rángatott*.

---

## 5. C. teszt – kamera és távirányítás (Lumaia Remote, gimbal nélkül is megy)

1. Lépj ki a Diag appból. Nyisd meg a **Lumaia Remote**-ot, és engedélyezd: Kamera, Mikrofon, Értesítések, Közeli eszközök.
2. **Hálózat:** Windows laptopon *Beállítások → Hálózat és internet → Mobil hozzáférési pont* (lehetőleg 5 GHz),
   vagy közös Wi-Fi. A telefon és az iPhone / iPad ugyanazon a hálózaton legyen.
3. Első indításkor a párosító ablak magától feljön (később: **QR** gomb a felső sáv jobb szélén).
   *Vezérlő* QR → iPhone kamerával olvasd be → Safari megnyitja a vezérlőt.
   Ha a telefon Wi-Fi-n is van és saját hotspotot is ad, a *Melyik hálózat címe?* résznél válaszd azt, amelyiken az iPhone van.
4. **Képarány (1.1.0 javítás):** tarts a kamera elé egy kör alakú tárgyat (tányér, óra) – a képen is körnek kell lennie,
   álló és fekvő helyzetben is. *Beállítások → Kijelző* alján látod: `Képkocka 1920×1080 · előnézet …° · stream …° · kijelző …°`
   és alatta `OS: 90° → OK`. Erről a sorról küldj képet. Dupla koppintás a képre: FIT ↔ FILL.
5. Ellenőrizd: van kép az iPhone-on is (nem elforgatott, nem nyújtott); integetéssel nézd a késést; *Felvétel* indítás / leállítás;
   *Fotó*; zoom; kameraváltás. A felvett videót nézd meg a Galériában is (arány, forgatás).
6. **Wi-Fi-kiesés:** felvétel közben kapcsold ki a hotspotot 10 másodpercre, majd vissza. A felvételnek folytatódnia kell
   (a fájl: *Galéria* / `Movies/LumaiaRemote`).
7. **iPad nézőként:** **QR** → *Csak néző* → beolvasás. A néző nem tud vezérelni.
7b. **4K (1.1.6):** a telefonon *Beállítások → Felvétel*: a *Kamera* sorban legyen **Fő** (hátsó), a *Felbontás* sorban **4K**.
   Válaszd a 4K-t, vegyél fel 10 másodpercet, és a Galériában nézd meg a videó adatait (3840×2160).
   Ha a panel tetején „Nem található hátsó kamera” áll: zárd be a Samsung Kamerát, nyomd meg a *Kamerák újrakeresése* gombot,
   ha kell, indítsd újra a telefont. Ha így sem jön elő, **küldj képernyőképet erről a részről** (kameraazonosítók és hibaüzenet).
   Nézd meg azt is, hogy a Samsung Kamera appban működik-e a hátsó kamera.
8. **35 m-es teszt:** a [HALOZATI_TESZT.md](HALOZATI_TESZT.md) szerint (`/tools/network` oldal az iPhone-on).

## 6. D. teszt – gimbal a fő appban (csak ha a B. teszt jó volt)

1. A Diag appot zárd be teljesen (egyszerre csak egy app csatlakozhat).
2. Lumaia Remote → *Gimbal* → *Keresés és csatlakozás* – vagy a webes vezérlőn a *Csatlakoztatás* gomb (a gimbal sora mellett).
   Magától rácsatlakozik a gimbalra (ami az Osmo protokollt hirdeti), és megjegyzi: legközelebb indításkor magától kapcsolódik.
   A csatlakozás csak hallgat. Az *ARM* gomb csak akkor aktív, ha a gimbal már érvényes kereteket küldött.
3. A *Haladó: kézi hangolás* részt hagyd alapon (10 egység/°/s) – 1.1.5-től a sebességet és az irányt az automatikus
   kalibrálás méri (F. teszt). A „szöghelyzet-visszajelzést ellenőriztem” pipát csak a **Diag 1.0.1**-es (vagy újabb)
   ellenőrzés alapján pipáld; a Középre és a pozíciók 1.1.5-től enélkül is működnek, mert a telefon saját érzékelőjét használják.
4. **ARM** → iPhone-on finoman a joystickkal. Próbáld ki a webes **STOP**-ot is.
5. Zárd be a Safari fület mozgás közben → a gimbalnak magától meg kell állnia (watchdog).

## 7. E. teszt – követés, lencsék, akku (1.1.4, gimbal nélkül is megy)

1. Webes vezérlő → *Beállítások → Követés* → *Alany követése* be, mód: **Digitális kivágás**.
   A videó tetején megjelenik: *Követés · alany keresése* → amikor beállsz a képbe: *alany rögzítve*.
2. Állj a kép közepén és gesztikulálj, lépj egyet-kettőt: a képnek **nem szabad billegnie**.
   Sétálj lassan oldalra: a kép simán utánad megy, és megáll, amikor megállsz.
3. Menj messzebb (5–10 m): a követésnek meg kell maradnia. Ha valaki elmegy előtted, a kijelölés maradjon rajtad.
4. Menj ki a képből 3–4 másodpercre, majd vissza: *elveszett, keresem* → vissza *rögzítve*.
5. A videó alján a lencsegombok (pl. `.5×  1×  3×  Elöl`): próbáld végig. Írd meg, mely gombok jelentek meg és működtek.
6. A felső sávban az akku mellett pár perc után megjelenik a becsült idő (pl. `78% ≈3ó 12p`), a gimbal mellett is (fekvő nézetben).

## 8. F. teszt – automatikus kalibrálás, Középre, pozíciók (1.1.5, csak ha a D. teszt jó volt)

A telefon a gimbalon, a gimbal **állványon vagy stabilan letéve**, kb. vízszintesen. A teszt alatt ne nyúlj hozzá.

1. Webes vezérlő → *Beállítások → Gimbal*. A *Kalibrálás és közép* kártyán a pozíció sorában ezt kell látnod:
   *(mért – telefon-szenzor)*. Élesítés után a joystickkal fordíts egy kicsit: jobbra → a *pásztázás* nő,
   felfelé → a *billentés* nő. (Kalibrálás előtt a joystick sebessége és iránya még a régi, becsült beállítás.)
2. **ARM** → *Automatikus kalibrálás*. Kb. 15 s: jobbra-balra (~16°), fel-le (~9°), majd dőlésben (~4°) mozog, lassan,
   és visszaáll. A kártyán: *Kalibrálva*, alatta tengelyenként a szorzó és az irány, a késés és az *ellenőrzés hibája*.
   Ha hibát ír (pl. *a tengely nem mozdult*, *a parancs másik tengelyt mozgatott*), írd meg pontosan, mit írt.
3. *Itt a közép* → a joystickkal fordítsd el jobbra ~60°-ot és kicsit le → *Középre*.
   Elvárt: simán visszaáll, a pozíció sor *0,0° / 0,0°* körül (±0,5°) áll meg, a kártyán *utolsó mozgás: célba ért*.
4. Mentsd el az 1-es pozíciót egy irányban, a 2-est egy másikban (a videó alatti 1–8 gombok hosszú nyomással),
   majd felváltva hívd elő őket: mindig ugyanoda álljon vissza.
5. Ha a dőléstengely reagált: billentsd a horizontot ±0,5° gombokkal, majd *Vízszintbe* → a horizont 0° körül.
6. Biztonság: mozgás közben nyomd meg a joystickot vagy a **STOP**-ot → azonnal álljon meg.
7. Ha bármikor rossz irányba indul: magától megáll *„Rossz irányba mozdult”* hibával. Ilyenkor STOP feloldása, ARM,
   és kalibráld újra – és írd meg, mikor történt.

---

## 9. Mit küldj vissza

- az A. és B. teszt riportját (`Letöltések/LumaiaRemote/lumaia-gimbal-….txt`) – a tartalmát bemásolhatod ide a chatbe;
- képernyőképet a *2. Kapcsolat és szolgáltatások* részről;
- képernyőképet a Lumaia Remote *Beállítások → Kijelző* soráról (képkocka / forgatás / OS);
- pár sort arról, mi működött és mi nem a C., D., E. és F. tesztben (késés, kép, felvétel, Wi-Fi-kiesés, 35 m, követés, lencsék, akku);
- az F. tesztből a *Kalibrálás és közép* kártya képernyőképét (szorzók, irányok, késés, ellenőrzés hibája).
- ha nincs 4K: a *Beállítások → Felvétel* rész képernyőképét (kameraazonosítók, hibaüzenet), és hogy a Samsung Kamera appban működik-e a hátsó kamera.

Ezek alapján frissítem a [hardver-kompatibilitási jelentést](HARDVER_KOMPATIBILITAS.md) és a [funkció-állapot listát](FUNKCIO_ALLAPOT.md).
Amíg ez nem történt meg, **egyik hardverfunkció sincs igazoltnak jelölve.**
