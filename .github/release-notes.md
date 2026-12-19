**Hardverteszt-build** – fordítani nem kell, a két APK közvetlenül letölthető a telefonra.

### Letöltés (Samsung Galaxy S21 FE)
- 📱 [{{REMOTE_APK}}](https://github.com/gaalp03/DJIOSMO/releases/download/{{TAG}}/{{REMOTE_APK}}) – fő app: kamera, felvétel, stream, távirányítás, gimbal
- 🔧 [{{DIAG_APK}}](https://github.com/gaalp03/DJIOSMO/releases/download/{{TAG}}/{{DIAG_APK}}) – gimbal Bluetooth diagnosztika

### Röviden
1. DJI Mimo kényszerített leállítása (egyszerre csak egy app csatlakozhat a gimbalhoz).
2. Mindkét APK letöltése és telepítése („Engedélyezés ebből a forrásból”, Play Protect: „Telepítés mindenképp”).
3. **A. teszt – Lumaia Gimbal Diag, csak olvasás:** keresés → csatlakozás → képernyőkép a „2. Kapcsolat” részről → riport mentése. Itt a gimbal egyetlen parancsot sem kap („Gimbalnak küldött parancskeretek: 0”).
4. **B. teszt – motor:** csak ha az A. teszt „Érvényes CRC-jű DUML keretek érkeznek” eredményt adott; addig a motorteszt nem is nyílik meg.
5. **C. teszt – Lumaia Remote:** kamera, felvétel, QR-párosítás iPhone-nal / iPaddel, Wi-Fi-kiesés, 35 m.
6. **E. teszt – követés, lencsék, akku** (gimbal nélkül is): digitális követés, `.5× 1× 3× Elöl` gombok, akku-becslés a felső sávban.
7. **F. teszt – automatikus kalibrálás és Középre** (1.1.5): Gimbal fül → ARM → *Automatikus kalibrálás* (kb. 15 s), majd *Itt a közép*, elfordítás, *Középre*.
8. **4K ellenőrzés** (1.1.6): telefonon Beállítások → Felvétel: van-e *Fő* kamera és *4K*. Ha „Nem található hátsó kamera” jelenik meg, képernyőkép róla (kameraazonosítók és hibaüzenet).

Részletes útmutató: [docs/HARDVER_TESZT.md](https://github.com/gaalp03/DJIOSMO/blob/{{TAG}}/docs/HARDVER_TESZT.md)

### Állapot – őszintén
- A build ebben a futásban lefordult, és az unit tesztek lefutottak (lásd a workflow naplóját).
- Valódi hardveren eddig (2026-12-18, S21 FE + OM SE): a diagnosztika csak-olvasás tesztje (4093 keret, 0 CRC-hiba, akku 92 %), és a motorteszten a yaw +30°/s parancsra a gimbal jó irányba mozdult. A stream képe álló helyzetben, torzítás nélkül jelent meg iPaden.
- **Nincs még kipróbálva hardveren:** a többi irány, a szöghelyzet-visszajelzés, a gimbal a fő appból (D. teszt), az 1.1.4 újdonságai (követés, lencsegombok, akku-becslés), az 1.1.5 újdonságai (automatikus kalibrálás, Középre/presetek zárt szabályozással, vízszintezés) és az 1.1.6 kamera-újrakeresése.
- **1.1.5 – miért nem ment eddig a Középre és a kalibrálás:** a Középre és a presetek a gimbal abszolút szögparancsát küldték, amit OM SE-n senki nem ellenőrzött, a pozíciót pedig csak becsülte az app; a „kalibrálás” egy kézi csúszka volt. Most a telefon saját forgásérzékelője méri a valódi helyzetet, a mozgás csak a (diagnosztikában működő) sebességparanccsal megy, az irányt, a sebességet és a késést pedig automatikus kalibrálás méri. Ez szimulációban tesztelt (fél fokon belül ér célba, rossz irány esetén azonnal megáll), valódi gimbalon még nem.
- **1.1.6 – nincs 4K:** az S21 FE-n a Kamera fülön csak két előlapi objektív látszott, hátsó egy sem, és az előlapi kamera legfeljebb 1080p-t tud. Az app eddig szó nélkül kihagyta az olvashatatlan kamerát. Most kiírja, mit listázott az Android és mi nem olvasható, újrakeres, és ha megjön a hátsó kamera, átvált rá. Felbontásválasztó a telefonon is van. A hiány oka még nem ismert, és telefonon még nem futott.
- Az Osmo Mobile SE motorvezérlése nem hivatalos, nyilvánosan visszafejtett protokollra épül → **kísérleti**.

### Technikai adatok
- Debug-aláírású teszt buildek, arm64-v8a, Android 10+ (minSdk 29). Commit: `{{SHA}}`.
- Minden kiadás ugyanazzal a kulccsal van aláírva (a kiadási folyamat ellenőrzi), ezért az új verzió frissítésként települ a régire: nem kell törölni, a beállítások és párosítások megmaradnak.
