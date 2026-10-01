import 'package:flutter/services.dart';

import '../models/engine_state.dart';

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

  /// GEÇİCİ — Aşama 2 / Adım 6'da silinecek.
  ///
  /// Aynı bağlantıyı iki kez kurar: biri mühürsüz (varsayılan ağ), biri hücresel
  /// ağa mühürlü. İki public IP farklıysa mühürleme bir şey değiştiriyor; kontrol
  /// patlayıp deney geçerse ARCHITECTURE.md §4.4 bu cihazda gerçek.
  Future<Map<Object?, Object?>> debugProbeCellular() async =>
      await _control.invokeMethod<Map<Object?, Object?>>('debugProbeCellular') ??
      const {};

  /// Akış başlamadan önceki tek seferlik durum sorgusu.
  Future<EngineState> currentState() async {
    final map = await _control.invokeMethod<Map<Object?, Object?>>('getState');
    return map == null ? EngineState.initial : EngineState.fromMap(map);
  }
}
