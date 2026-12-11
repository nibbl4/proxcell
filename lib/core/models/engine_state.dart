/// Motorun tek durum modeli.
///
/// Elle yazıldı, `freezed` kullanılmadı: Aşama 1'de tek model var, üç paket +
/// kod üretim adımı bunun için ağır. Model sayısı artınca (Aşama 5, istemci
/// listesi) `freezed`'a geçilecek.
///
/// Alan isimleri Kotlin tarafındaki `Channels.StateKey` ile birebir eşleşmeli.
library;

enum EngineStatus {
  idle,
  starting,
  active,
  failed;

  static EngineStatus parse(Object? raw) => switch (raw) {
    'starting' => EngineStatus.starting,
    'active' => EngineStatus.active,
    'failed' => EngineStatus.failed,
    _ => EngineStatus.idle,
  };
}

/// Kotlin tarafındaki `Channels.ErrorCode` karşılığı.
///
/// **Niçin kod var, mesaj yetmiyor.** Ekran her hataya bir *çözüm düğmesi* koyuyor ve
/// hangi düğme olduğunu bilmek zorunda. Mesaj metnini ayrıştırmak kırılgan olurdu:
/// metin kullanıcıya göre değişir, kod değişmez.
enum EngineErrorCode {
  /// Wi-Fi radyosu kapalı. Açılınca başlatma kendiliğinden sürüyor (2 dk pencere).
  wifiOff,

  /// `createGroup` BUSY döndü ama Wi-Fi açık. Çözüm: radyoyu kapat-aç.
  busy,

  /// `NEARBY_WIFI_DEVICES` yok (§4.5). Çözüm: uygulama ayarları.
  permission,

  /// Cihaz Wi-Fi Direct desteklemiyor. **Çözümü yok** — düğme de konmuyor.
  unsupported,

  /// P2P kanalı düştü. Çözüm: yeniden Başlat.
  channelLost,

  unknown;

  static EngineErrorCode parse(Object? raw) => switch (raw) {
    'wifiOff' => EngineErrorCode.wifiOff,
    'busy' => EngineErrorCode.busy,
    'permission' => EngineErrorCode.permission,
    'unsupported' => EngineErrorCode.unsupported,
    'channelLost' => EngineErrorCode.channelLost,
    _ => EngineErrorCode.unknown,
  };
}

/// Kotlin tarafındaki `Channels.CloseCode` karşılığı — tünel **niçin** kendiliğinden
/// kapandı.
///
/// **Niçin [EngineErrorCode]'dan ayrı.** Boşta kapanma ve pil eşiği bir hata değil,
/// uygulanmış bir politika: ekran bunları kırmızı "Hata" diye değil, gri "Kapalı" diye
/// gösterip altına gerekçeyi yazıyor. `EngineErrorCode`'un sözleşmesi ayrıca "her kod bir
/// çözüm düğmesi üstlenir" — burada çözüm zaten ekranın birincil düğmesi (Başlat), ikinci
/// bir düğme gürültü olurdu.
enum EngineCloseCode {
  /// Trafiksizlik eşiği doldu (§7'nin en etkili optimizasyon kalemi).
  idleShutdown,

  /// Pil kapanma eşiğinin altına düştü.
  batteryLow,

  /// Kullanıcı durdurdu ya da hiç açılmadı — gerekçe cümlesi de yok.
  none;

  static EngineCloseCode parse(Object? raw) => switch (raw) {
    'idleShutdown' => EngineCloseCode.idleShutdown,
    'batteryLow' => EngineCloseCode.batteryLow,
    _ => EngineCloseCode.none,
  };
}

/// Kotlin tarafındaki `Channels.ProxyStatus` karşılığı — `ProxyState` alt tipleri.
enum ProxyStatus {
  stopped,
  listening,
  failed;

  static ProxyStatus parse(Object? raw) => switch (raw) {
    'listening' => ProxyStatus.listening,
    'failed' => ProxyStatus.failed,
    _ => ProxyStatus.stopped,
  };
}

class EngineState {
  const EngineState({
    required this.status,
    this.ssid,
    this.passphrase,
    this.ownerAddress,
    this.connectedDeviceCount = 0,
    this.band,
    this.errorMessage,
    this.errorCode = EngineErrorCode.unknown,
    this.closeReason,
    this.closeCode = EngineCloseCode.none,
    this.proxyStatus = ProxyStatus.stopped,
    this.proxyPort,
    this.proxyHttpPort,
    this.proxyErrorMessage,
    this.cellularReady = false,
    this.cellularInterface,
    this.activeConnections = 0,
    this.bytesUp = 0,
    this.bytesDown = 0,
    this.sessionUp = 0,
    this.sessionDown = 0,
    this.totalUp = 0,
    this.totalDown = 0,
    this.batteryLevel = -1,
    this.batteryCharging = false,
    this.batteryWarning,
  });

  /// Köprüden ilk durum gelene kadar geçerli olan varsayım.
  static const EngineState initial = EngineState(status: EngineStatus.idle);

  /// Kotlin `Long` → Dart `int`: `StandardMessageCodec` int64 taşıyor, yani
  /// `as int?` doğru — `num`'a uzanmak gerekmiyor.
  factory EngineState.fromMap(Map<Object?, Object?> map) => EngineState(
    status: EngineStatus.parse(map['status']),
    ssid: map['ssid'] as String?,
    passphrase: map['passphrase'] as String?,
    ownerAddress: map['ownerAddress'] as String?,
    connectedDeviceCount: (map['connectedDeviceCount'] as int?) ?? 0,
    band: map['band'] as String?,
    errorMessage: map['errorMessage'] as String?,
    errorCode: EngineErrorCode.parse(map['errorCode']),
    closeReason: map['closeReason'] as String?,
    closeCode: EngineCloseCode.parse(map['closeCode']),
    proxyStatus: ProxyStatus.parse(map['proxyStatus']),
    proxyPort: map['proxyPort'] as int?,
    proxyHttpPort: map['proxyHttpPort'] as int?,
    proxyErrorMessage: map['proxyErrorMessage'] as String?,
    cellularReady: (map['cellularReady'] as bool?) ?? false,
    cellularInterface: map['cellularInterface'] as String?,
    activeConnections: (map['activeConnections'] as int?) ?? 0,
    bytesUp: (map['bytesUp'] as int?) ?? 0,
    bytesDown: (map['bytesDown'] as int?) ?? 0,
    sessionUp: (map['sessionUp'] as int?) ?? 0,
    sessionDown: (map['sessionDown'] as int?) ?? 0,
    totalUp: (map['totalUp'] as int?) ?? 0,
    totalDown: (map['totalDown'] as int?) ?? 0,
    batteryLevel: (map['batteryLevel'] as int?) ?? -1,
    batteryCharging: (map['batteryCharging'] as bool?) ?? false,
    batteryWarning: map['batteryWarning'] as String?,
  );

  final EngineStatus status;

  /// Grup ayaktayken ağın adı. `DIRECT-` ile başlar.
  final String? ssid;
  final String? passphrase;

  /// Grup sahibinin adresi — pratikte `192.168.49.1`, ama varsayılmıyor:
  /// Kotlin tarafında `WifiP2pInfo.groupOwnerAddress`'ten okunuyor. Aşama 2'de
  /// proxy'nin bind ettiği adres bu (ARCHITECTURE.md §2).
  final String? ownerAddress;

  /// P2P katmanının verdiği bağlı cihaz sayısı. IP vermez — o bilgi proxy
  /// katmanından gelir (§4.3).
  final int connectedDeviceCount;

  /// Grubun kurulduğu band: `5GHz`, `auto`. Ölçüm için — §7'de 5 GHz tercih
  /// ediliyor ama her cihazda kurulamıyor.
  final String? band;

  final String? errorMessage;

  /// [errorMessage]'ın makine okunur eşi — ekranın çözüm düğmesi buna bakıyor.
  final EngineErrorCode errorCode;

  /// Tünel kendiliğinden kapandıysa gerekçesi; kullanıcı durdurduysa **null**.
  ///
  /// `status` yine `idle` — grup gerçekten yok, yani durum yalan söylemiyor. Bu alan
  /// yalnız "niçin yok" sorusunu cevaplıyor ve ekranın `idle` dalında gösteriliyor.
  final String? closeReason;

  /// [closeReason]'ın makine okunur eşi.
  final EngineCloseCode closeCode;

  // --- proxy katmanı (Aşama 2 / Adım 6) ---

  final ProxyStatus proxyStatus;

  /// Dinlenen port — `listening` değilken null. Hardcode edilmiyor: tavan ve port
  /// Kotlin tarafının kararı, ekran onu rapor ediyor.
  final int? proxyPort;

  /// HTTP proxy portu. **null ise port açılamadı** (başka bir uygulama tutuyor olabilir)
  /// ve proxy yalnız SOCKS5 ile çalışıyor — ekran bunu söylemek zorunda (§7).
  final int? proxyHttpPort;
  final String? proxyErrorMessage;

  /// Hücresel ağ referansı geçerli mi (ARCHITECTURE.md §4.4).
  ///
  /// Bu `false`ken grup ayakta ve proxy dinliyor olabilir ama dış bağlantı
  /// açılamaz — §7'nin "sessiz başarısızlık"ı tam olarak bu hal.
  final bool cellularReady;

  /// `rmnet0` gibi. Teşhis için: "internet çalışmıyor"u adb kablosu olmadan
  /// ekranda görünür kılıyor.
  final String? cellularInterface;

  // --- sayaçlar: yalnızca `getState` taşıyor ---
  //
  // Durum akışı bunları taşımıyor (§7, "seyrek arayüz güncellemesi"): bir sayfa
  // yüklemede binlerce kez değişiyorlar. Akıştan gelen bir olayda hepsi 0 okunur, o
  // yüzden ekran bunları **akıştan değil** `getState`i periyodik çağıran bir timer'dan
  // besliyor (`_UsageCard`) ve son bilinen değeri saklıyor.

  final int activeConnections;
  final int bytesUp;
  final int bytesDown;

  /// Bu `start()`'tan beri taşınan bayt. Proxy sayaçlarından farkı: grup yeniden
  /// kurulsa da (ayar değişikliği, adres değişimi) sıfırlanmıyor.
  final int sessionUp;
  final int sessionDown;

  /// Kurulumdan beri taşınan bayt — kalıcı, `SharedPreferences`'ta. Süreç ölse de
  /// yaşıyor; sıfırlaması kullanıcıda.
  final int totalUp;
  final int totalDown;

  /// Pil yüzdesi; **-1 = okunamadı ya da motor hiç tik atmadı.**
  ///
  /// Sayaçlarla aynı yoldan geliyor (`getState`): pil seviyesi olay güdümlü basılırsa
  /// her yüzde değişimi bütün durumu yayınlar ve Flutter'ı uyandırırdı. Native tarafta
  /// örnekleme dakikada bir, servisin tick'inde.
  final int batteryLevel;
  final bool batteryCharging;

  /// Pil uyarı cümlesi; **null ise uyarı yok.**
  ///
  /// Metni native taraf üretiyor (`BatteryPolicy.note`) çünkü eşiği ve "şarjda ama pil
  /// düşüyor" kuralını bilen taraf orası. Ekranın eşiği ayrıca çekip karşılaştırması,
  /// kuralın kopyasını iki yerde tutmak olurdu.
  final String? batteryWarning;

  int get sessionBytes => sessionUp + sessionDown;
  int get totalBytes => totalUp + totalDown;

  bool get isActive => status == EngineStatus.active;
  bool get isBusy => status == EngineStatus.starting;

  /// Grup ayakta ve paylaşılabilir bilgi eksiksiz mi.
  bool get hasCredentials => ssid != null && passphrase != null;

  /// Laptop'ın gerçekten internete çıkabileceği hal — üç koşulun **hepsi**.
  ///
  /// Grup ayakta + dinleyici açık yetmiyor: hücresel referans yoksa her dış soket
  /// `REP 0x03` ile reddedilir. Ekranın "hazır" demesi bu üçlüye bağlı.
  bool get isTunnelReady =>
      isActive && proxyStatus == ProxyStatus.listening && cellularReady;

  @override
  String toString() =>
      'EngineState(${status.name}, ssid: $ssid, owner: $ownerAddress, '
      'devices: $connectedDeviceCount, band: $band, '
      'error: $errorMessage (${errorCode.name}), '
      'proxy: ${proxyStatus.name}:$proxyPort, cellular: $cellularReady '
      '($cellularInterface), close: $closeReason (${closeCode.name}), '
      'batt: $batteryLevel)';
}
