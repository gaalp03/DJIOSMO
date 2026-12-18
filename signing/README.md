# Aláíró kulcs

Az Android csak akkor telepíti az új verziót a régire (törlés nélkül, a beállítások és párosítások megtartásával),
ha **ugyanazzal a kulccsal** van aláírva, és a `versionCode` nagyobb. A Lumaia APK-k tanúsítványa (SHA-256):
`2d19683c9994015bba9a96bfbf83989cecec25abcd9d94e86f52b235cc306dfe` (`cert-sha256.txt`).

A kulcsfájl (`lumaia.keystore`) **nincs a repóban**: a repó nyilvános, és aki megszerzi, „frissítést” írhatna alá az appodhoz.
Tartsd biztonságos helyen, ne oszd meg. Ahol kell:

- **Saját gépen (`build.ps1`):** másold ide: `signing\lumaia.keystore`. A `.gitignore` miatt nem kerül fel GitHubra.
  Ha hiányzik, a build szól, és az APK más kulccsal készül (nem települ frissítésként).
- **GitHub kiadás („APK release” workflow):** repó *Settings → Secrets and variables → Actions → New repository secret*,
  név: `LUMAIA_KEYSTORE_B64`, érték: a kulcsfájl base64-ben. Windows PowerShellben a vágólapra teszi:
  `[Convert]::ToBase64String([IO.File]::ReadAllBytes("lumaia.keystore")) | Set-Clipboard`

A kiadási folyamat leáll, ha nincs kulcs, vagy az APK tanúsítványa nem egyezik a fentivel, így nem jelenhet meg
olyan kiadás, amely csak törlés után települne.

Ha a kulcs elveszik, a következő verzió már nem települ frissítésként: egyszer törölni kell a régi appot
(a párosítások is elvesznek), és új kulccsal kell folytatni (`cert-sha256.txt` frissítése).
