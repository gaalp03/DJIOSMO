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

Részletes útmutató: [docs/HARDVER_TESZT.md](https://github.com/gaalp03/DJIOSMO/blob/{{TAG}}/docs/HARDVER_TESZT.md)

### Állapot – őszintén
- A build ebben a futásban lefordult, és az unit tesztek lefutottak (lásd a workflow naplóját).
- **Valódi telefonon, gimbalon és hálózaton még semmi nincs kipróbálva.**
- Az Osmo Mobile SE motorvezérlése nem hivatalos, nyilvánosan visszafejtett protokollra épül (OM2/3/4-en tesztelték, SE-n nem) → **kísérleti**.

### Technikai adatok
- Debug-aláírású teszt buildek, arm64-v8a, Android 10+ (minSdk 29). Commit: `{{SHA}}`.
- Az új verzió frissítésként települ a régire (nem kell törölni), ha ugyanazzal a kulccsal van aláírva. Ha mégis „ütközik / nincs telepítve” hibát kapsz, akkor más kulccsal készült: csak ilyenkor töröld a régit.
