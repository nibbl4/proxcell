# Proxcell — İlerleme

> Bu dosya "neredeyiz" sorusunun tek cevabı. Mimari ve kararlar için `ARCHITECTURE.md`.
> Her adım tamamlandığında güncellenir. Kural (ARCHITECTURE.md §11): her oturumda tek aşama.

**Şu an:** Aşama 1 **tamamlandı**. Sıradaki: Aşama 2 — en basit proxy (henüz planlanmadı).

---

## Aşama 1 — P2P grubu  [6/6] ✅ TAMAMLANDI

Hedef: Butona bas, Wi-Fi Direct grubu kurulsun, SSID + parola ekranda görünsün,
MacBook o ağa bağlansın. **İnternet gelmeyecek — gelmemeli.**

- [x] **Adım 0** — İskelet + PROGRESS.md + git
- [x] **Adım 1** — Manifest izinleri + minSdk 33 · `flutter build apk --debug` ✓,
      birleştirilmiş manifest doğrulandı: minSdk 33 / targetSdk 36 /
      `neverForLocation` yerinde / `ACCESS_FINE_LOCATION` yok (§4.5)
- [x] **Adım 2** — Köprü iskeleti (MethodChannel + EventChannel, P2P yok)
      · **doğrulandı: test device (test device model, Android 16) / 29.09**
      · Komut yönü: logcat `stop()` → `start()` → 1.5s → `sahte grup ayakta`
      · Durum yönü: ekran IDLE → STARTING → ACTIVE, ara durumda buton devre dışı
- [x] **Adım 3** — Gerçek P2P grubu (`P2pGroupManager`)
      · **doğrulandı: test device / 29.09**
      · Grup kuruldu, `dumpsys wifip2p` teyit etti, SSID + owner arayüze ulaştı
      · Durdurma: `grup kaldırıldı` → `groupFormed: false`
      · Eski grup temizliği: grup ayaktayken 2. kez Başlat → önceki kaldırıldı,
        yenisi BUSY almadan kuruldu
- [x] **Adım 4** — İzin akışı + kontrol ekranı
      · **doğrulandı: test device / 29.09, temiz kurulumdan**
      · İzin ekranı → sistem diyaloğu → onay → kontrol ekranı, otomatik geçiş
      · İlk açılışta doğru şekilde "izin ver" gösterdi, "ayarlara git" değil
      · Başlat → SSID, parola, telefon adresi, band ekranda
- [x] **Adım 5** — Gerçek cihaz doğrulaması · **29.09, test device ↔ MacBook**
      · MacBook ağa bağlandı, telefonun DHCP'si `192.168.49.94` verdi
      · Varsayılan rota `192.168.49.1`, ping 4/4 kayıpsız (ort. 19 ms)
      · **İnternet gelmedi (http 000) — Aşama 1'in doğru sonucu**
      · Telefon tarafı: `numConnectedClients` 0→1, komşu tablosunda
        `192.168.49.94` REACHABLE görünüyor

### Ölçümler (Adım 5'te doldurulacak)

| Ne | Değer |
| --- | --- |
| Grup hangi band ile kuruldu | **5 GHz** — AUTO'ya düşmedi, fallback hiç devreye girmedi |
| Kanal frekansı | 5785 / 5805 MHz (iki ayrı oturum) |
| `groupOwnerAddress` | **192.168.49.1** — ölçüldü, varsayılmadı |
| P2P arayüzü | `p2p-wlan0-0` — Aşama 2'de proxy'nin bind hedefi |
| Grup kurulma süresi | ~345 ms (`durationTakenToConnectMillis`) |
| MacBook'a verilen IP | **192.168.49.94** (/24, gateway 192.168.49.1) |
| Telefona ping | 4/4, kayıpsız, ort. **19 ms** (min 7.3 / maks 42.6) |
| İnternet (Aşama 1'de olmamalı) | Gelmedi — `curl` http 000 ✅ |
| Ekran kapanınca grup ne kadar yaşıyor | — (Aşama 4'ün konusu) |

### Engeller

_(yok)_

### Açık iş

- **Yeniden adlandırma cihazda doğrulanmadı.** Proje `netshare` → `proxcell` oldu
  (paket, kanal isimleri, SSID, log etiketi). `flutter analyze` ve `build apk` temiz,
  ama telefon USB'den çıkarıldığı için cihazda çalıştırılamadı. Telefon takılınca:
  `adb uninstall com.nibbl4.netshare` (eski paket), sonra kur ve grubu bir kez kur.

### Cihaz notları

- Ekran kapalıyken `adb exec-out screencap` siyah gelir; önce
  `adb shell input keyevent KEYCODE_WAKEUP`, ardından kaydırarak kilit açılıyor (PIN yok).
- Buton koordinatları (1080x2340): Başlat `539 2048`, Durdur `539 2204`.
- Ekran zaman aşımı test için 30000 → 600000 ms yapıldı. **Test bitince geri alınacak:**
  `adb shell settings put system screen_off_timeout 30000`
- Gözlem: uygulama arka plana düşünce (Ayarlar öne geldi) grup ayakta kaldı.
  Aşama 4'ün asıl sınavı ekran kapalı + uzun süre; bu henüz o test değil.

---

## Aşama 2 — En basit proxy  [0/?]

Tek bağlantı, tek hedef, tünel. Başarı: laptop'ta bir sayfa açılıyor.
**En riskli aşama** — ARCHITECTURE.md §4.4'teki yanlış arayüz problemi burada çıkacak.

Aşama 1'den devralınan zemin:

- Proxy'nin dinleyeceği adres: `192.168.49.1` (`EngineState.ownerAddress`'ten gelir,
  hardcode edilmeyecek — grup her kurulduğunda yeniden okunuyor)
- P2P arayüzü: `p2p-wlan0-0`
- İstemciden telefona TCP yolu açık (ping doğrulandı)
- `INTERNET` izni release manifest'ine eklenecek (şu an sadece debug'da var)

_Henüz planlanmadı._

## Aşama 3 — Proxy'yi ciddileştir  [0/?]
## Aşama 4 — Servise taşı  [0/?]
## Aşama 5 — Arayüz  [0/?]

---

## Kararlar (ARCHITECTURE.md'den sapmalar)

| Sapma | Gerekçe |
| --- | --- |
| `freezed` + `json_serializable` + `build_runner` yok | Tek model var. Aşama 5'te
  model sayısı artınca eklenecek. |
| `riverpod` yok | Tek ekran, tek stream; `StreamBuilder` yeterli. Aşama 5'te. |
| **`permission_handler` yok** | Paket `compileSdk 37` dayatıyor, AGP 9.0.1 azami 36
  öneriyor ve android-37 platformu kurulu değil. İzin native tarafa alındı
  (`permission/NearbyWifiPermission.kt` + köprüde 3 metot), UI Flutter'da kaldı.
  **Sonuç: Flutter tarafı sıfır bağımlılık.** |

## Ortam

| | Durum |
| --- | --- |
| Flutter | 3.44.0 stable · Dart 3.12.0 |
| Android SDK | 36.1.0 · compileSdk/targetSdk 36 · minSdk 33 |
| Paket | `com.nibbl4.proxcell` |
| Ağ adı (SSID) | `DIRECT-px-Proxcell` |
| Test cihazı | test device · **Android 16 (API 36)** |
| adb | PATH'te değil: `~/Library/Android/sdk/platform-tools/adb` |

Emülatörde Wi-Fi Direct çalışmıyor (§11) — Adım 3'ten itibaren doğrulama test device üzerinde.
