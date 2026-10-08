import 'package:flutter/services.dart';

import '../models/engine_state.dart';
import '../models/group_settings.dart';
import '../models/setup_status.dart';

/// Kotlin tarafındaki `PermissionGateway.Status` karşılığı.
enum PermissionStatus {
  granted,
  denied,

  /// Sadece sistem ayarlarından açılabilir.
  permanentlyDenied;

  static PermissionStatus parse(Object? raw) => switch (raw) {
    'granted' => PermissionStatus.granted,
    'permanentlyDenied' => PermissionStatus.permanentlyDenied,
    _ => PermissionStatus.denied,
  };
}

/// Kotlin motoruna açılan tek kapı.
///
/// ARCHITECTURE.md §3: komutlar [_control] üzerinden aşağı iner ve cevap bekler,
/// durum [_state] üzerinden yukarı akar ve sorulmadan gelir.
///
/// **Flutter tarafında soket kodu belirirse yanlış yoldayız demektir (§3).**
/// Bu dosyanın altında ağ katmanı yok, olmayacak.
class NativeBridge {
  NativeBridge();

  /// İsimler Kotlin tarafındaki `Channels` sabitleriyle eşleşmeli.
  static const MethodChannel _control = MethodChannel(
    'com.nibbl4.proxcell/control',
  );
  static const EventChannel _state = EventChannel('com.nibbl4.proxcell/state');

  Stream<EngineState>? _stateStream;

  /// Motorun durum akışı. Kotlin tarafı son durumu sakladığı için yeni
  /// dinleyici bağlandığında anında güncel değeri alır.
  Stream<EngineState> get state => _stateStream ??= _state
      .receiveBroadcastStream()
      .map((event) => EngineState.fromMap(event as Map<Object?, Object?>));

  /// Grubu kurmaya başla. Hemen döner — sonuç [state] akışından gelir.
  Future<void> startGroup() => _control.invokeMethod<void>('startGroup');

  Future<void> stopGroup() => _control.invokeMethod<void>('stopGroup');

  // --- ayarlar ve veri sayacı ---
  //
  // Doğrulama Kotlin'de: kuralları dayatan `WifiP2pConfig` (SSID öneki, 32 bayt sınırı,
  // WPA2'nin 8-63 karakteri), yani bilginin kaynağı o taraf. Buradaki iş sadece taşımak.

  Future<GroupSettings> settings() async {
    final map = await _control.invokeMethod<Map<Object?, Object?>>('getSettings');
    return GroupSettings.fromMap(map ?? const {});
  }

  /// Kaydeder; grup ayaktaysa Kotlin tarafı grubu yeni ad/parolayla yeniden kurar.
  ///
  /// Doğrulama hatasında [InvalidSettingsException] atar — mesaj Kotlin'den gelir ve
  /// olduğu gibi ekranda gösterilir.
  Future<GroupSettings> saveSettings({
    required String groupName,
    required String passphrase,
  }) async {
    try {
      final map = await _control.invokeMethod<Map<Object?, Object?>>(
        'saveSettings',
        {'groupName': groupName, 'passphrase': passphrase},
      );
      return GroupSettings.fromMap(map ?? const {});
    } on PlatformException catch (e) {
      if (e.code == 'invalidSettings') {
        throw InvalidSettingsException(e.message ?? 'Ayarlar kaydedilemedi');
      }
      rethrow;
    }
  }

  Future<EngineState> resetUsage() async {
    final map = await _control.invokeMethod<Map<Object?, Object?>>('resetUsage');
    return map == null ? EngineState.initial : EngineState.fromMap(map);
  }

  // --- izin akışı (§4.5: tek izin, NEARBY_WIFI_DEVICES) ---
  //
  // Flutter paketi yerine köprü kullanılıyor: tek izin için 10 paketlik
  // bağımlılık ağacı ve compileSdk 37 zorunluluğu geliyordu.

  Future<PermissionStatus> permissionStatus() async =>
      PermissionStatus.parse(
        await _control.invokeMethod<String>('permissionStatus'),
      );

  /// Sistem diyaloğunu açar ve kapanmasını bekler.
  Future<PermissionStatus> requestPermission() async =>
      PermissionStatus.parse(
        await _control.invokeMethod<String>('requestPermission'),
      );

  Future<void> openAppSettings() =>
      _control.invokeMethod<void>('openAppSettings');

  // --- kurulum adımları (§7 savunma katmanı 2) ---
  //
  // Durum akıştan değil **buradan** okunuyor: muafiyet olay güdümlü bir şey değil, ve
  // kullanıcı sistem ekranından döndüğünde ekran kendisi soruyor.

  Future<SetupStatus> setupStatus() async {
    final map = await _control.invokeMethod<Map<Object?, Object?>>('setupStatus');
    return map == null ? SetupStatus.unknown : SetupStatus.fromMap(map);
  }

  /// Muafiyet diyaloğunu açar. Hemen döner — sonuç, kullanıcı geri geldiğinde
  /// [setupStatus] ile okunur.
  Future<void> openBatteryExemption() =>
      _control.invokeMethod<void>('openBatteryExemption');

  /// Samsung'un bakım ekranını açar.
  ///
  /// `false` dönerse o ekran bu cihazda yok ve uygulama detay ayarlarına düşüldü —
  /// çağıran bunu kullanıcıya söylemek zorunda, yoksa yanlış ekran açıldı sanılıyor.
  Future<bool> openAppSleepSettings() async =>
      await _control.invokeMethod<bool>('openAppSleepSettings') ?? false;

  /// Doğrulanamayan adımın tek kaydı (bkz. [SetupStatus.sleepStepDone]).
  Future<SetupStatus> markSleepStepDone(bool done) async {
    final map = await _control.invokeMethod<Map<Object?, Object?>>(
      'markSleepStepDone',
      {'done': done},
    );
    return map == null ? SetupStatus.unknown : SetupStatus.fromMap(map);
  }

  Future<void> markSetupSeen() =>
      _control.invokeMethod<void>('markSetupSeen');

  // --- hata kartlarının çözüm düğmeleri (Adım 1b) ---
  //
  // Radyoyu uygulama açamıyor (`setWifiEnabled` Android 10'dan beri no-op); tek
  // yapılabilecek doğru ekrana götürmek. Panel kayan bir yüzey, uygulamadan çıkılmıyor.

  Future<void> openWifiPanel() => _control.invokeMethod<void>('openWifiPanel');

  Future<void> openInternetPanel() =>
      _control.invokeMethod<void>('openInternetPanel');

  /// Akış başlamadan önceki tek seferlik durum sorgusu.
  Future<EngineState> currentState() async {
    final map = await _control.invokeMethod<Map<Object?, Object?>>('getState');
    return map == null ? EngineState.initial : EngineState.fromMap(map);
  }
}
