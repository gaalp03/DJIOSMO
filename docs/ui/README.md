# Felület – képernyőképek (1.1.0)

Ezeket a képeket a `HudLayoutTest` (Robolectric, valódi Android-rajzolás a JVM-en) és a böngészős
smoke-teszt (Playwright) készíti. A kamerakép helyén **tesztábra** van: egy körnek körnek kell maradnia –
ez mutatja, hogy az előnézet nem torzít. Valódi telefonon készült kép nincs köztük.

| Kép | Mit mutat |
|---|---|
| `android-fekvo-felvetel.jpg` | S21 FE fekvő, felvétel közben: felső sáv (felbontás, ISO, zár, WB, fókusz · hálózat, hőmérséklet, akku, QR), bal eszköztár (STOP, gimbal, fókusz, expozíció, rács, beállítások), jobb oldal (zoom, fotó, REC, kameraváltás – felvétel alatt tiltva), alsó sáv (időkód, tárhely, hangszint, vezérlők, formátum) |
| `android-allo-felvetel.jpg` | ugyanez állóban |
| `android-fekvo-nincs-halozat.jpg` | hálózat nélkül, kevés akkuval és hellyel (piros jelzések) |
| `android-fekvo-kijelzonagyitas.jpg` | „kijelző nagyítása” max (480 dpi, 800×360 dp) |
| `android-parositas-fekvo.jpg`, `android-parositas-allo.jpg` | párosítás: nagy QR fehér alapon, cím, PIN, másolás, új kódok, hálózatválasztás |
| `android-expozicio.jpg` | expozíció / fehéregyensúly panel |
| `android-kijelzo-beallitas.jpg` | Beállítások → Kijelző: FIT/FILL, rács, sötétítés, képkocka-diagnosztika |
| `android-fekvo-angol.jpg` | angol nyelven |
| `web-iphone-fekvo.jpg`, `web-iphone-allo.jpg`, `web-ipad.jpg` | webes vezérlő ugyanabban a stílusban |

Minden konfigurációban (10 kijelzőbeállítás × 2 állapot + panelek) a teszt ellenőrzi: minden vezérlő a
képernyőn belül van, az érinthető elemek nem fedik egymást, nincs levágott felirat, az előnézet képaránya
pontos, és minden gomb koppintásra a megfelelő műveletet indítja.
