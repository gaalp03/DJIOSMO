# OBS útmutató (opcionális)

Az OBS-integráció egy **külön, elhagyható modul** (`:obs`). A kamera, a felvétel, a vezérlés és a gimbal
nélküle is teljesen működik; ha nincs rá szükség, a build `-NoObs` kapcsolóval nélküle is elkészül.

Az OBS a telefon képét egy **Böngészőforráson (Browser Source)** keresztül kapja: ez egy tiszta,
overlay nélküli WebRTC-vevő oldal. Telepíteni semmit nem kell az OBS-be.

## 1. Az OBS-cím megkeresése

A telefonon: **QR (párosítás) → lent: OBS (opcionális modul) → OBS Browser Source cím**, például:

```
http://192.168.137.23:8080/obs?k=fZlelngrgjaxfQH_DE6o-Q
```

A `k=` kulcs védi a képet a hálózat többi felhasználójától. **Ne oszd meg.** Ha kiszivárgott:
*Új OBS kulcs* → a régi cím azonnal érvénytelen, az OBS-ben frissítsd az URL-t.
A kulcs újraindítás után is megmarad, így az OBS-jelenet nem romlik el.

## 2. Böngészőforrás felvétele

1. OBS → *Források* → **+** → **Böngésző** (Browser) → név: „Lumaia kamera”.
2. **URL:** a fenti cím.
3. **Szélesség:** `1920`, **Magasság:** `1080`.
4. **Hang vezérlése OBS-en keresztül** (*Control audio via OBS*): **bekapcsolva** – így a hang megjelenik a keverőben.
5. *Oldal frissítése, amikor a jelenet aktívvá válik*: **kikapcsolva** (különben minden jelenetváltáskor újracsatlakozik).
6. *Forrás leállítása, ha nem látható*: **kikapcsolva**.
7. Egyéni CSS: hagyd üresen.
8. OK → a forráson jobb klikk → *Átalakítás → Képernyőhöz igazítás*.

## 3. URL-paraméterek

A cím végére `&` jellel fűzhetők:

| Paraméter | Érték | Hatás |
|---|---|---|
| `profile` | `quality` (alap) / `balanced` / `performance` | 1080p60 / 1080p30 / 720p30 |
| `audio=0` | – | hang nélkül (ha külön mikrofont használsz az OBS-ben) |
| `audioDelay` | `0`…`5000` (ms) | hang késleltetése szájszinkronhoz |
| `fit` | `contain` (alap) / `cover` / `fill` | kitöltés módja |
| `loss` | `hold` (alap) / `black` | jelvesztéskor utolsó kép marad vagy fekete |
| `diag=1` | – | kis diagnosztikai felirat (beállításhoz; élesben vedd ki) |

Példa: `http://192.168.137.23:8080/obs?k=KULCS&profile=balanced&audioDelay=120`

## 4. Szájszinkron beállítása

1. Tapsolj a kamera előtt, és figyeld a képet és a hangsávot az OBS-ben.
2. Ha a hang előbb jön, növeld az `audioDelay` értéket (pl. 80 → 120 → 160 ms).
3. Alternatíva: OBS *Hang speciális tulajdonságai* → *Szinkronizálási eltolás*.

## 5. Mit bír ki az OBS-kapcsolat

- **Független a vezérlőktől:** ha az iPhone lezár, a Safari háttérbe kerül vagy a vezérlő lecsatlakozik, az OBS-kép megy tovább.
- **Automatikus újracsatlakozás:** Wi-Fi-kimaradás vagy a telefon újraindulása után a vevő magától újrapróbálkozik; addig az utolsó képkocka marad (`loss=hold`).
- Az OBS-kliens **nem vezérelhet** semmit (csak kulcskockát kérhet).
- A telefon helyi felvétele független a streamtől: hálózati hiba nem rontja a felvételt.

## 6. Ajánlott OBS-beállítások

- *Beállítások → Videó*: alap- és kimeneti felbontás 1920×1080, FPS 30 vagy 60 (a választott profilhoz igazítva).
- A laptop maradjon töltőn, energiagazdálkodás: *Legjobb teljesítmény*.
- Windows hotspot esetén az OBS-t futtató laptop maga a hotspot – ez a legrövidebb út a telefontól az OBS-ig.

## 7. Ha nem jelenik meg kép

| Tünet | Teendő |
|---|---|
| „hiányzó vagy érvénytelen kulcs” | a kulcsot lecserélték: másold be újra a címet a telefonról |
| fekete kép, `diag=1` mellett „WS ok” de nincs kép | a stream-munkamenetek száma elérte a maximumot (4) – zárj be egy nézőt |
| semmi nem töltődik be | a laptop és a telefon nincs egy hálózaton / kliens-izoláció – lásd [HIBAELHARITAS.md](HIBAELHARITAS.md) |
| akadozó kép | `profile=balanced` vagy `performance`; 5 GHz Wi-Fi; lásd [HALOZATI_TESZT.md](HALOZATI_TESZT.md) |
| nincs hang | *Hang vezérlése OBS-en keresztül* be; a vezérlőben *Stream hang* be; `audio=0` ne legyen az URL-ben |

## 8. SRT / RTSP

Nincs megvalósítva. Az OBS Browser Source + WebRTC megoldás kisebb késést ad és nem igényel plugint.
Ha később SRT/RTSP kell, az a `:obs` modul cseréjével/bővítésével megoldható a többi modul módosítása nélkül.
