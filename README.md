# Proxcell

Android telefonu yerel bir Wi-Fi erişim noktasına çeviren, bağlanan dizüstülerin TCP
trafiğini cihaz üzerindeki bir proxy sunucusundan hücresel ağa taşıyan açık kaynaklı
uygulama.

> **Durum:** Aşama 1/5 tamamlandı — Wi-Fi Direct grubu çalışıyor, dizüstü bağlanıyor.
> Proxy motoru henüz yok, yani **henüz internet taşımıyor.** İlerleme: [PROGRESS.md](PROGRESS.md)

## Neden proxy, neden router değil

Standart tethering'de telefon router gibi davranır: dizüstünün ürettiği IP paketi
telefona gelir, telefon başlığını değiştirip operatöre iletir. Paket bir cihazdan
geçtiği için TTL bir azalır ve operatör arkada başka cihaz olduğunu anlayabilir.

Proxcell'de dizüstünün paketi telefonda **biter**. Telefon o isteği okuyup hedefe kendi
soketini açar. Çıkan paket kernel'in yeni ürettiği pakettir: TTL 64, hiçbir yerden
geçmemiş, telefonun kendi trafiği.

```
dizüstü ──TCP──► telefondaki proxy ──yeni soket──► hücresel ağ ──► hedef
         (burada biter)      (burada başlar)
```

## Şifreleme

**Proxy TLS'i sonlandırmaz, kör röle olarak çalışır.** Şifreleme dizüstü ile hedef site
arasında kurulur; proxy'nin elinde anlamsız baytlar vardır. Kod tabanında TLS kütüphanesi,
sertifika yönetimi veya şifre çözme kodu yok ve olmayacak — telefona kök sertifika
kurulmasını gerektirirdi, bu da projenin başlama sebebinin tersi olurdu.

## Mimari

Ağ motorunun tamamı Kotlin'de; Flutter yalnızca arayüz.

```
┌────────────────────────────────────────────┐
│  Flutter — sadece arayüz                   │
└──────┬──────────────────────────▲──────────┘
       │ MethodChannel            │ EventChannel
       │ (başlat, durdur)         │ (durum akışı)
┌──────▼──────────────────────────┴──────────┐
│  Kotlin motoru                             │
│   P2pGroupManager   Wi-Fi Direct grubu     │
│   NioProxyServer    SOCKS5 (Aşama 2-3)     │
│   CellularBinder    hücresel mühürleme     │
└────────────────────────────────────────────┘
```

Motoru Kotlin'de tutmanın sebebi ayak izi: Kotlin-only servis ~10-15 MB'da kalır,
başsız Flutter motoruyla birlikte 50-60 MB'a çıkar. Android bellek sıkıştığında büyük
süreçleri önce öldürür — proxy ölünce dizüstü internetini sessizce kaybeder.

Flutter tarafı şu an **sıfır bağımlılık** kullanıyor.

## Yol haritası

| Aşama | Ne | Durum |
| --- | --- | --- |
| 1 | Wi-Fi Direct grubu, dizüstü bağlanıyor | ✅ tamamlandı |
| 2 | En basit proxy — tek bağlantı, tek tünel | sırada |
| 3 | Selector döngüsü, çoklu bağlantı, HTTP CONNECT | — |
| 4 | Foreground service, ekran kapalı hayatta kalma | — |
| 5 | İstemci listesi, sayaçlar, QR, pil uyarıları | — |

## Kurulum

Gereksinimler: Flutter 3.44+, Android SDK 36, Android 13+ (API 33) cihaz.

```bash
flutter pub get
flutter run
```

Wi-Fi Direct emülatörde çalışmaz — gerçek cihaz gerekir.

## Kapsam dışı

- **Operatör tespiti atlatma.** Kör röle trafiği görmez; değiştirmek TLS'i sonlandırmayı
  gerektirir.
- **UDP taşıma.** SOCKS5'in `UDP ASSOCIATE` modunu istemci tarafında kimse kullanmıyor.
  Pratik sonuç: Chrome'da QUIC kapatılmalı, yoksa "proxy bozuk" sanılır.
- **VpnService yaklaşımı.** UDP'nin gerçek çözümü ama kendi TCP yığınını yazmayı gerektirir.
- **iOS istemci.** Sadece macOS ve Windows dizüstü hedefleniyor.

## Bilinen sınırlar

| Ortam | Durum |
| --- | --- |
| macOS sistem proxy | SOCKS5 ayrı satır, sağlam |
| Windows sistem proxy | SOCKS desteği zayıf; PAC daha güvenilir |
| .NET / Java uygulamaları | Sistem ayarını sıklıkla okumuyor |
| VPN istemcileri | Proxy üzerinden çalışmaz |

Bu kullanım büyük olasılıkla abonelik sözleşmesini ihlal eder. Tespit edilirse hız
kısıtlaması veya ek ücretlendirme gelebilir — teknik değil, ticari risk.

## Dokümanlar

- [ARCHITECTURE.md](ARCHITECTURE.md) — mimari, kararlar ve gerekçeleri, reddedilen alternatifler
- [PROGRESS.md](PROGRESS.md) — aşama aşama ilerleme, cihaz ölçümleri
