# Telepítési útmutató

## 1. Mire lesz szükség

| Eszköz | Szerep |
|---|---|
| Samsung Galaxy S21 FE (Android 12+; a build minimum Android 10) | kamera, felvétel, stream, szerver, gimbal-kapcsolat |
| DJI Osmo Mobile SE | gimbal (motorvezérlés: kísérleti, lásd lent) |
| iPhone / iPad (Safari) | vezérlő vagy néző – app telepítése nélkül |
| Windows laptop (Chrome/Edge, opcionálisan OBS) | build, vezérlő, OBS-vevő |
| Wi-Fi router **vagy** Windows mobil hotspot **vagy** a telefon saját hotspotja | helyi hálózat; internet nem kell |

## 2. Build Windowson (egy kattintás)

1. Töltsd le / klónozd a projektet, pl. `C:\LumaiaRemote` (lehetőleg ékezet és szóköz nélküli útvonal).
2. Dupla katt a **`build.bat`**-ra.
   - Ha nincs JDK 17+, felajánlja a Microsoft OpenJDK 21 telepítését (`winget`). Android Studio megléte esetén annak beépített JDK-ját használja.
   - Ha nincs Android SDK, felajánlja a letöltését a `%LOCALAPPDATA%\Android\Sdk` mappába (kb. 1 GB), és elfogadja a licenceket.
   - Lefuttatja a unit teszteket, lefordítja mindkét APK-t, és bemásolja őket a **`dist\`** mappába SHA-256 ellenőrzőösszeggel.
3. Kapcsolók PowerShellből: `.\build.ps1 -SkipTests`, `-AllAbis` (univerzális APK), `-NoObs` (OBS modul nélkül), `-Install` (telepítés USB-n), `-Yes` (kérdések nélkül).

Az első build internetet igényel (Gradle, könyvtárak, SDK). Ha a vállalati proxy/vírusirtó blokkolja a letöltést, futtasd otthoni hálózaton.

**Linux/macOS:** `./gradlew test assembleDebug` (JDK 17+ és Android SDK kell, `ANDROID_HOME` beállítva).
APK-k: `app/build/outputs/apk/debug/app-debug.apk`, `diagnostics/build/outputs/apk/debug/diagnostics-debug.apk`.

## 3. Telepítés a telefonra

**0) Fordítás nélkül:** a kész APK-k a GitHub Release-ben vannak – lásd [HARDVER_TESZT.md](HARDVER_TESZT.md) 1–2. lépés.

**A) USB-n (ajánlott):** Telefonon *Beállítások → A telefon névjegye → Szoftverinformáció → Buildszám* 7× koppintás → *Fejlesztői beállítások → USB-hibakeresés* be. Utána `.\build.ps1 -Install`.

**B) Fájlként:** másold át a két APK-t (USB, Quick Share), nyisd meg a *Saját fájlok* appban, és engedélyezd az „Ismeretlen alkalmazások telepítése” opciót a fájlkezelőnek.

> Debug APK: a Play Protect figyelmeztethet („Ismeretlen fejlesztő”) – ez saját buildnél normális.

## 4. Samsung-beállítások (fontos a stabil működéshez)

- *Beállítások → Akkumulátor → Háttérhasználati korlátok*: a Lumaia Remote **ne** legyen „Alvó” vagy „Mélyalvó” alkalmazás.
- *Beállítások → Alkalmazások → Lumaia Remote → Akkumulátor → Nincs korlátozás*.
- Hosszú felvételhez: töltő csatlakoztatva, tok nélkül, ne tűző napon (a telefon melegedésnél automatikusan csökkenti a stream minőségét, a felvételt nem állítja le).
- Wi-Fi: lehetőleg **5 GHz**-es hálózat. A Wi-Fi „Intelligens Wi-Fi / automatikus váltás mobilnetre” funkciót érdemes kikapcsolni.

## 5. Első indítás

1. Indítsd el a **Lumaia Remote**-ot → engedélyezd: Kamera, Mikrofon, Értesítések, Közeli eszközök (Bluetooth).
2. A telefon értesítést mutat („Lumaia Remote fut”) – ez a háttérszolgáltatás; ettől fut tovább képernyőzár és sötét mód alatt is.
3. Felül látod a címet (pl. `● http://192.168.0.23:8080`). Ha „Nincs Wi-Fi / hotspot kapcsolat”, csatlakozz hálózatra.

## 6. Hálózat kiválasztása

| Megoldás | Mikor jó | Megjegyzés |
|---|---|---|
| Otthoni/irodai router (5 GHz) | a legjobb hatótáv és stabilitás | a routeren a „vendéghálózat / AP-izoláció” legyen kikapcsolva |
| Windows mobil hotspot (laptop) | terepen, OBS-szel | *Beállítások → Hálózat → Mobil hotspot*, sáv: 5 GHz (ha az AX201 engedi). Cím tipikusan `192.168.137.x` |
| A telefon saját hotspotja | laptop nélkül, csak iPhone/iPad | a telefon Wi-Fi-je ilyenkor nem csatlakozik máshová; a cím a hotspot interfészé |

Kliens-izoláció gyanújánál (a cím nem nyílik meg más eszközről): [HIBAELHARITAS.md](HIBAELHARITAS.md#1-a-cím-nem-nyílik-meg).

## 7. Távirányító párosítása

**iPhone / iPad:**
1. Első indításkor a párosító ablak magától feljön; később a felső sáv jobb szélén lévő **QR** gombbal nyitható meg.
2. iPhone *Kamera* appal olvasd be a nagy (vezérlő) QR-kódot → Safari megnyitja és automatikusan párosít.
3. Ajánlott: *Megosztás → Hozzáadás a főképernyőhöz* → teljes képernyős, app-szerű vezérlő.
4. Forgasd fekvőbe. iPhone-on alul balra joystick, jobbra felvétel/zoom/fókusz, középen presetek és sebesség.

**Laptop / másik eszköz PIN-nel:** nyisd meg a kiírt címet, és írd be a 6 jegyű PIN-t (a PIN vezérlési jogot ad). Csak nézői joghoz a kis „csak nézőként” QR-kódot használd.
5 hibás próbálkozás után az adott IP egy időre ki van tiltva.

**Több vezérlő:** egyszerre mindig **egy** aktív vezérlő mozgat; a többiek nézők. Átadás: a másik eszközön koppints a felső kapcsolat-jelzőre (vagy *Beállítások → Eszközök → vezérlés kérése*) → az aktív vezérlő jóváhagyja („Átadom”); 15 s válasz nélkül a kérés elutasítottnak számít. Ha senki nem vezérel, az első kérő azonnal megkapja. A vészleállító (STOP) **minden** párosított eszközön működik.

**Kódok cseréje:** *QR → Új kódok* (a párosított eszközök bent maradnak), vagy lent *Minden kód cseréje + összes eszköz kijelentkeztetése* (pl. ha idegen is látta a QR-kódot).

## 8. Gimbal (DJI Osmo Mobile SE)

Előfeltétel: a gimbal aktiválva van és frissítve a hivatalos **DJI Mimo** appal. Utána a Mimo-t **zárd be teljesen**
(a gimbal egyszerre csak egy appal tart Bluetooth-kapcsolatot).

1. Először a **Lumaia Diagnostics** APK-val végezd el a tesztet: [GIMBAL_DIAGNOSZTIKA.md](GIMBAL_DIAGNOSZTIKA.md).
2. Ha a diagnosztika „DUML confirmed”/„CANDIDATE” eredményt ad és a motorteszt helyes irányba, megfelelő sebességgel mozgatott: Lumaia Remote → **Gimbal** → Keresés → Csatlakozás → a diagnosztikában mért sebesség-egység beállítása → **ARM**.
3. Ha a protokoll nem található, a kapcsolat passzív marad (nem küld parancsot), a joystick ilyenkor a **digitális PTZ**-t (stream-kivágás) mozgatja, ha az be van kapcsolva.

## 9. OBS (opcionális)

Lásd [OBS_UTMUTATO.md](OBS_UTMUTATO.md). A rendszer OBS és laptop nélkül is teljes értékű.

## 10. Leállítás

Telefon: *Beállítások → Kilépés (szolgáltatás leállítása)*, vagy az értesítés **Leállítás** gombja.
Folyamatban lévő felvétel leállításkor lezárul és mentődik (`Filmek/LumaiaRemote`).
