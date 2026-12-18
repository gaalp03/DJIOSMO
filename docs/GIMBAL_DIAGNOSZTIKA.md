# Gimbal diagnosztika (Lumaia Gimbal Diag APK)

A DJI **nem ad nyilvános SDK-t** az Osmo Mobile SE-hez. A motorvezérlés egy nyilvános, visszafejtett
protokollra épül, amit eddig OM2/OM3/OM4 modelleken próbáltak ki – **az OM SE-n nem igazolt**.
Ez az APK arra való, hogy kiderüljön: a te gimbalod (a te firmware-ed) beszéli-e ezt a protokollt,
és ha igen, milyen beállításokkal. A Lumaia Remote motoros funkciói csak ezután használhatók.

A diagnosztika soha nem kerüli meg a gimbal védelmeit, nem ír firmware-t, és nem küld olyan parancsot,
ami nincs a nyilvános leírásban (sebesség- és szögparancs, valamint a gimbal saját üzeneteinek olvasása).

## Előkészítés

1. A gimbal aktiválva és frissítve a **DJI Mimo** appal (ez csak a hivatalos appal lehetséges).
2. **DJI Mimo teljes bezárása** (Legutóbbi appok → bezárás). Ha a Mimo kapcsolódva marad, a gimbal nem fogad mást.
3. Telefon befogva, kiegyensúlyozva, a gimbal **stabil, sík felületen**, körülötte szabad hely (kábel, kéz ne legyen útban).
4. Gimbal bekapcsolva, akku > 30 %.

## 1. Keresés

*Keresés indítása* → a valószínű DJI eszközök a lista elejére kerülnek („valószínű Osmo”). 15 s után a keresés leáll.
Ha nincs találat: Bluetooth be, „Közeli eszközök” engedély, Mimo bezárva, gimbal újraindítása.

## 2. Kapcsolat és protokoll-értékelés

*Csatlakozás* után az APK kilistázza a GATT szolgáltatásokat és jellemzőket, majd értékel:

| Értékelés | Jelentés | Teendő |
|---|---|---|
| **NOT_FOUND** | nincs FFF0 szolgáltatás | ezzel a módszerrel **nincs motorvezérlés**; a Lumaia Remote passzív marad. Riport mentése és megosztása. |
| **PARTIAL** | FFF0 van, de FFF4 (értesítés) vagy FFF5 (írás) hiányzik/más | motorvezérlés nem javasolt; riport. |
| **CANDIDATE** | FFF0/FFF4/FFF5 megvan | még nem bizonyíték; várj néhány másodpercet az értesítésekre. A motorteszt még zárva. |
| **DUML_CONFIRMED** | a gimbal érvényes CRC-jű DUML kereteket küld | a csak-olvasó vizsgálat sikeres, a keretezés egyezik a leírással – a motorteszt feloldódik |

Az „Értesítések” sor mutatja: hány keret jött, hány CRC-helyes / hibás. Ha jön akku-adat, az is megjelenik.

**Csak olvasás:** élesítésig az APK csak hallgat. Az egyetlen írás a szabványos Bluetooth értesítés-feliratkozás
(CCCD leíró), ami nem gimbal parancs. A „Gimbalnak küldött parancskeretek” sor ezt bizonyítja: élesítés előtt **0**.
A „visszatartva” szám azt mutatja, hányszor akadályozta meg a kapu, hogy parancs menjen ki (pl. leválasztáskor,
háttérbe váltáskor nem küld felesleges stop-parancsot, ha előtte nem volt mozgás).

## 3. Szögvisszajelzés (nem igazolt)

A nyilvános leírás nem dokumentálja a szögjelentést; az APK egy **feltételezett** dekódolást mutat.
Fordítsd el lassan a markolatot, vagy mozgasd a gimbalt a saját joystickjával (élesítés nem kell):
- ha a kijelzett yaw/pitch/roll követi a valós mozgást → **„A szögek követik a valós mozgást”**;
- ha nem → **„Nem egyeznek”**.

Csak egyező eredmény esetén kapcsold be a Lumaia Remote-ban: *Gimbal → Hangolás → „A szöghelyzet-visszajelzést ellenőriztem”*.
Enélkül a rendszer becsült pozícióval dolgozik (presetek, határok kevésbé pontosak; elakadás-érzékelés nincs).

## 4. Kézi motorteszt (kísérleti)

Csak DUML_CONFIRMED értékelésnél érhető el: az FFF0/FFF4/FFF5 megvan **és** a „CRC jó” szám nagyobb mint 0. Addig az élesítés gomb meg sem jelenik, és a háttérlogika is elutasítja.

1. Pipáld ki mindhárom nyilatkozatot (rögzítés, szabad mozgástér, kísérleti protokoll + ismert hardverhiba).
2. **Élesítés.** A nagy piros **STOP** mindig látható; megnyomása azonnal nulla sebességet küld kétszer (ha előtte volt mozgás), és hatástalanít.
3. Állíts be kis sebességet (pl. 5 °/s).
4. **Tartsd lenyomva** a Balra / Jobbra / Fel / Le gombot. Elengedéskor azonnal leáll; egyhuzamban legfeljebb 3 másodpercig mozog.
5. Minden próba után rögzítsd a megfigyelést: *Mozgott, jó irányba* / *rossz irányba* / *Nem mozdult* / *Hibás / rángatott*.
6. **Sebesség-egység kalibrálása:** a leírás nem adja meg a sebesség mértékegységét. Mérd le: 10 °/s-on 3 s nyomva tartás után
   kb. 30°-ot kell fordulnia. Ha csak 15°-ot fordul, duplázd az „egység / °/s” értéket; ha 60°-ot, felezd.
   Ugyanezt az értéket add meg a Lumaia Remote *Gimbal → Hangolás* csúszkáján.
7. *Lépés* gombok: ±5° relatív szögparancs 1 s alatt – ezzel a szögparancs iránya és nagysága ellenőrizhető.

Ha az alkalmazás háttérbe kerül (pl. hívás, képernyőzár), a motorteszt automatikusan vészleállít.

**Ismert időszakos gimbalhiba:** ha rángatást, magától leállást vagy szokatlan hangot tapasztalsz, nyomd meg a STOP-ot,
és a megfigyelésnél jelöld *Hibás / rángatott*-ként. Szoftverből ez nem javítható – ilyenkor a motoros funkciókat ne használd.

## 5. Napló és export

*Megosztás* (pl. e-mailbe) vagy *Mentés a Letöltésekbe* (`Letöltések/LumaiaRemote/…txt`). A riport tartalmazza:
eszköz- és Android-adatok, GATT-fa, értékelés, értesítés-statisztika, az utolsó keretek hexában, a megfigyeléseid és a beállított sebesség-egység.
Ez alapján dönthető el, hogy a motorvezérlés az OM SE-n megbízhatóan működik-e.

## Mi történik a Lumaia Remote-ban az eredménytől függően

| Diagnosztika eredménye | Lumaia Remote viselkedése |
|---|---|
| NOT_FOUND / PARTIAL | kapcsolódás után „protocol_not_found” hiba, **nem küld parancsot**; joystick → digitális PTZ |
| CANDIDATE/DUML, de a motorteszt hibás | ne élesítsd (ARM) – a gimbal kézi/gyári módban használható |
| CANDIDATE/DUML és a motorteszt jó | ARM után: joystick, presetek, szekvenciák, panoráma, fizikai tracking (mind kísérleti) |
