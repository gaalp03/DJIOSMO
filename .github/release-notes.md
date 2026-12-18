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

Részletes útmutató: [docs/HARDVER_TESZT.md](https://github.com/gaalp03/DJIOSMO/blob/{{TAG}}/docs/HARDVER_TESZT.md)

### Állapot – őszintén
- A build ebben a futásban lefordult, és az unit tesztek lefutottak (lásd a workflow naplóját).
- Valódi hardveren eddig (2026-12-18, S21 FE + OM SE): a diagnosztika csak-olvasás tesztje (4093 keret, 0 CRC-hiba, akku 92 %), és a motorteszten a yaw +30°/s parancsra a gimbal jó irányba mozdult. A stream képe álló helyzetben, torzítás nélkül jelent meg iPaden.
- **Nincs még kipróbálva hardveren:** a többi irány, a szöghelyzet-visszajelzés, Középre/presetek, a gimbal a fő appból (D. teszt), és az 1.1.4 újdonságai (követés, lencsegombok, akku-becslés).
- Az Osmo Mobile SE motorvezérlése nem hivatalos, nyilvánosan visszafejtett protokollra épül → **kísérleti**.

### Technikai adatok
- Debug-aláírású teszt buildek, arm64-v8a, Android 10+ (minSdk 29). Commit: `{{SHA}}`.
- Minden kiadás ugyanazzal a kulccsal van aláírva (a kiadási folyamat ellenőrzi), ezért az új verzió frissítésként települ a régire: nem kell törölni, a beállítások és párosítások megmaradnak.
