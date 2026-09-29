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

class EngineState {
  const EngineState({
    required this.status,
    this.ssid,
    this.passphrase,
    this.ownerAddress,
    this.connectedDeviceCount = 0,
    this.band,
    this.errorMessage,
  });

  /// Köprüden ilk durum gelene kadar geçerli olan varsayım.
  static const EngineState initial = EngineState(status: EngineStatus.idle);

  factory EngineState.fromMap(Map<Object?, Object?> map) => EngineState(
    status: EngineStatus.parse(map['status']),
    ssid: map['ssid'] as String?,
    passphrase: map['passphrase'] as String?,
    ownerAddress: map['ownerAddress'] as String?,
    connectedDeviceCount: (map['connectedDeviceCount'] as int?) ?? 0,
    band: map['band'] as String?,
    errorMessage: map['errorMessage'] as String?,
  );

  final EngineStatus status;

  /// Grup ayaktayken ağın adı. `DIRECT-` ile başlar.
  final String? ssid;
  final String? passphrase;

  /// Grup sahibinin adresi — pratikte `192.168.49.1`, ama varsayılmıyor:
  /// Kotlin tarafında `WifiP2pInfo.groupOwnerAddress`'ten okunuyor. Aşama 2'de
  /// proxy'nin bind edeceği adres bu (ARCHITECTURE.md §2).
  final String? ownerAddress;

  /// P2P katmanının verdiği bağlı cihaz sayısı. IP vermez — o bilgi Aşama 2'de
  /// proxy katmanından gelecek (§4.3).
  final int connectedDeviceCount;

  /// Grubun kurulduğu band: `5GHz`, `auto`. Ölçüm için — §7'de 5 GHz tercih
  /// ediliyor ama her cihazda kurulamıyor.
  final String? band;

  final String? errorMessage;

  bool get isActive => status == EngineStatus.active;
  bool get isBusy => status == EngineStatus.starting;

  /// Grup ayakta ve paylaşılabilir bilgi eksiksiz mi.
  bool get hasCredentials => ssid != null && passphrase != null;

  @override
  String toString() =>
      'EngineState(${status.name}, ssid: $ssid, owner: $ownerAddress, '
      'devices: $connectedDeviceCount, band: $band, error: $errorMessage)';
}
