# İlerleme

> Bu dosya "neredeyiz" sorusunun tek cevabı. Mimari ve kararlar için `ARCHITECTURE.md`.
> Her adım tamamlandığında güncellenir. Kural (ARCHITECTURE.md §11): her oturumda tek aşama.

**Şu an:** Aşama 1 — Adım 2 · kod hazır, **telefonda doğrulama bekliyor**

---

## Aşama 1 — P2P grubu  [2/6]

Hedef: Butona bas, Wi-Fi Direct grubu kurulsun, SSID + parola ekranda görünsün,
MacBook o ağa bağlansın. **İnternet gelmeyecek — gelmemeli.**

- [x] **Adım 0** — İskelet + PROGRESS.md + git
- [x] **Adım 1** — Manifest izinleri + minSdk 33 · `flutter build apk --debug` ✓,
      birleştirilmiş manifest doğrulandı: minSdk 33 / targetSdk 36 /
      `neverForLocation` yerinde / `ACCESS_FINE_LOCATION` yok (§4.5)
- [~] **Adım 2** — Köprü iskeleti (MethodChannel + EventChannel, P2P yok)
      · `flutter analyze` temiz, `build apk --debug` ✓, Kotlin sınıfları derlendi
      · **telefonda doğrulanmadı** — test device USB'ye takılınca `flutter run`
- [ ] **Adım 3** — Gerçek P2P grubu (`P2pGroupManager`)
- [ ] **Adım 4** — İzin akışı + kontrol ekranı
- [ ] **Adım 5** — Gerçek cihaz doğrulaması (MacBook bağlanıyor)

### Ölçümler (Adım 5'te doldurulacak)

| Ne | Değer |
| --- | --- |
| Grup hangi band ile kuruldu | — (5 GHz mi, AUTO'ya mı düştü) |
| `groupOwnerAddress` | — (192.168.49.1 bekleniyor, ölçülecek) |
| MacBook'a verilen IP | — |
| Ekran kapanınca grup ne kadar yaşıyor | — (Aşama 4'ün hedefi buradan çıkar) |

### Engeller

- Telefon USB'ye bağlı değil. Adım 2'den itibaren her doğrulama test device üzerinde.

---

## Aşama 2 — En basit proxy  [0/?]

Tek bağlantı, tek hedef, tünel. Başarı: laptop'ta bir sayfa açılıyor.
**En riskli aşama** — ARCHITECTURE.md §4.4'teki yanlış arayüz problemi burada çıkacak.

_Aşama 1 bitmeden planlanmayacak._

## Aşama 3 — Proxy'yi ciddileştir  [0/?]
## Aşama 4 — Servise taşı  [0/?]
## Aşama 5 — Arayüz  [0/?]

---

## Ortam

| | Durum |
| --- | --- |
| Flutter | 3.44.0 stable · Dart 3.12.0 |
| Android SDK | 36.1.0 · compileSdk/targetSdk 36 · minSdk 33 |
| Paket | `com.nibbl4.netshare` |
| Test cihazı | test device · **Android 16 (API 36)** |
| adb | PATH'te değil: `~/Library/Android/sdk/platform-tools/adb` |

Emülatörde Wi-Fi Direct çalışmıyor (§11) — Adım 3'ten itibaren doğrulama test device üzerinde.
