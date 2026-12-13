# Cappibara Browser Android — Panduan Build & Force Update

Panduan ringkas untuk build APK rilis, deploy ke `cappibara-browser.pages.dev`, dan memaksa user Android update tanpa perlu mencari-cari lokasi Gradle/JDK lagi.

## Lokasi Tools Lokal

- **JAVA_HOME (JDK 17):** `C:\Users\Administrator\AndroidTools\jdk-17.0.21+9`
- **Gradle 8.7:** `C:\Users\Administrator\AndroidTools\gradle-8.7\bin\gradle.bat`
- **Android SDK:** `C:\Users\Administrator\AndroidTools\sdk` (sudah terdaftar di `local.properties`)
- **Folder Website & Hosting APK:** `C:\Users\Administrator\.gemini\antigravity\scratch\Coulosial AI\cappibara-website`

---

## Langkah 1 — Naikkan Versi APK

Buka `app/build.gradle.kts`, lalu naikkan `versionCode` (+1) dan `versionName`:

```kotlin
defaultConfig {
    applicationId = "com.msb.browser"
    minSdk = 24
    targetSdk = 34
    versionCode = 6        // naikkan +1 setiap rilis baru
    versionName = "1.3.2"  // sesuaikan versi rilis
    setProperty("archivesBaseName", "CappibaraBrowser")
}
```

---

## Langkah 2 — Build APK Release & Copy ke Folder Website

Jalankan perintah PowerShell berikut dari mana saja:

```powershell
$env:JAVA_HOME = "C:\Users\Administrator\AndroidTools\jdk-17.0.21+9"
cd "C:\Users\Administrator\.gemini\antigravity\scratch\Coulosial AI\cappibara-android"
& "C:\Users\Administrator\AndroidTools\gradle-8.7\bin\gradle.bat" assembleRelease
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Copy-Item "app\build\outputs\apk\release\CappibaraBrowser-release.apk" `
  "C:\Users\Administrator\.gemini\antigravity\scratch\Coulosial AI\cappibara-website\CappibaraBrowser.apk" -Force

# Verifikasi versionCode & versionName di APK tujuan sebelum deploy
& "C:\Users\Administrator\AndroidTools\sdk\build-tools\34.0.0\aapt2.exe" dump badging `
  "C:\Users\Administrator\.gemini\antigravity\scratch\Coulosial AI\cappibara-website\CappibaraBrowser.apk" | Select-String "package:"
```

> Penting: Nama file tujuan **wajib** `CappibaraBrowser.apk` (bukan `CappibaraBrowser-release.apk`) karena `index.html` dan `update_url` API mengarah ke `/CappibaraBrowser.apk`. Jika salah nama, user akan terjebak loop update wajib terus-menerus.
> Catatan: Keystore rilis (`cappibara-release.jks`) sudah terkonfigurasi otomatis di `app/build.gradle.kts`.

---

## Langkah 3 — Deploy APK ke Cloudflare Pages

Deploy folder `CappibaraWebsite` agar link download di `https://cappibara-browser.pages.dev` langsung memakai APK terbaru:

```powershell
cd "C:\Users\Administrator\.gemini\antigravity\scratch\Coulosial AI\cappibara-website"
npx wrangler pages deploy . --project-name=cappibara-browser --branch=main
```

---

## Langkah 4 — Paksa User Android Update (`min_version_code`)

Setelah APK baru ter-deploy, naikkan `min_version_code` di backend supaya aplikasi versi lama otomatis memunculkan dialog wajib update.

> Penting: Jaga kerahasiaan `X-Admin-Secret` Anda (ganti `<ADMIN_SECRET>` dengan secret admin yang aktif).

```powershell
$newVersionCode = 6  # samakan dengan versionCode di Langkah 1
$headers = @{
  "X-Admin-Secret" = "<ADMIN_SECRET>"
  "Content-Type"   = "application/json"
}

$cur = Invoke-RestMethod -Uri "https://cappibara-browser.pages.dev/api/plans" -Method Get
$cur.min_version_code = $newVersionCode
# Opsional: samakan teks pesan update dengan versionName terbaru
# $cur.update_message = "Versi terbaru Cappibara Browser v1.3.2 tersedia. Unduh dan pasang langsung dari aplikasi untuk melanjutkan."
$body = $cur | ConvertTo-Json -Depth 10

Invoke-RestMethod -Uri "https://ai.coulosial.xyz/api/admin/cappibara/plans" -Headers $headers -Method Post -Body $body

# Verifikasi live
$pub = Invoke-RestMethod -Uri "https://cappibara-browser.pages.dev/api/plans" -Method Get
Write-Output ("live min_version_code=" + $pub.min_version_code)
```
