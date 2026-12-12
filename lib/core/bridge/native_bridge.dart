import 'package:flutter/material.dart' show ThemeMode;
import 'package:flutter/services.dart';

import '../models/engine_state.dart';
import '../models/group_settings.dart';
import '../models/power_settings.dart';
import '../models/setup_status.dart';
import '../models/usage_history.dart';

/// Counterpart of `PermissionGateway.Status` on the Kotlin side.
enum PermissionStatus {
  granted,
  denied,

  /// Can only be enabled from the system settings.
  permanentlyDenied;

  static PermissionStatus parse(Object? raw) => switch (raw) {
    'granted' => PermissionStatus.granted,
    'permanentlyDenied' => PermissionStatus.permanentlyDenied,
    _ => PermissionStatus.denied,
  };
}

/// The single door into the Kotlin engine.
///
/// ARCHITECTURE.md §3: commands go down through [_control] and wait for a reply,
/// state flows up through [_state] and arrives unasked.
///
/// **If socket code ever shows up on the Flutter side, we are on the wrong track (§3).**
/// There is no network layer under this file and there will not be one.
class NativeBridge {
  NativeBridge();

  /// Names must match the `Channels` constants on the Kotlin side.
  static const MethodChannel _control = MethodChannel(
    'com.nibbl4.proxcell/control',
  );
  static const EventChannel _state = EventChannel('com.nibbl4.proxcell/state');

  Stream<EngineState>? _stateStream;

  /// The engine's state stream. Since the Kotlin side keeps the latest state, a new
  /// listener gets the current value immediately on connecting.
  Stream<EngineState> get state => _stateStream ??= _state
      .receiveBroadcastStream()
      .map((event) => EngineState.fromMap(event as Map<Object?, Object?>));

  /// Starts forming the group. Returns immediately — the result arrives on the [state] stream.
  Future<void> startGroup() => _control.invokeMethod<void>('startGroup');

  Future<void> stopGroup() => _control.invokeMethod<void>('stopGroup');

  // --- settings and the data counter ---
  //
  // Validation is in Kotlin: `WifiP2pConfig` enforces the rules (SSID prefix, 32-byte
  // limit, WPA2's 8-63 characters), so that side is the source of truth. The job here is only to carry.

  Future<GroupSettings> settings() async {
    final map = await _control.invokeMethod<Map<Object?, Object?>>(
      'getSettings',
    );
    return GroupSettings.fromMap(map ?? const {});
  }

  /// Saves; if the group is up, the Kotlin side re-forms the group with the new name/password.
  ///
  /// Throws [InvalidSettingsException] on a validation error — the message comes from
  /// Kotlin and is shown on screen as is.
  Future<GroupSettings> saveSettings({
    required String groupName,
    required String passphrase,
    required String band,
  }) async {
    try {
      final map = await _control.invokeMethod<Map<Object?, Object?>>(
        'saveSettings',
        {'groupName': groupName, 'passphrase': passphrase, 'band': band},
      );
      return GroupSettings.fromMap(map ?? const {});
    } on PlatformException catch (e) {
      if (e.code == 'invalidSettings') {
        throw InvalidSettingsException(
          e.message ?? 'Settings could not be saved',
        );
      }
      rethrow;
    }
  }

  // --- power settings (Stage 4 / Step 3) ---
  //
  // Kept apart from `settings`/`saveSettings`: the side effect of that path is **re-forming
  // the group** (the SSID of a live group cannot be changed), so saving drops the connected
  // laptop. Changing a battery threshold has no such cost.

  Future<PowerSettings> powerSettings() async {
    final map = await _control.invokeMethod<Map<Object?, Object?>>(
      'getPowerSettings',
    );
    return map == null ? PowerSettings.fallback : PowerSettings.fromMap(map);
  }

  /// Saves; the thresholds take effect on the next service tick, **the group does not drop.**
  ///
  /// Throws [InvalidSettingsException] on a validation error — the message comes from
  /// Kotlin (`PowerSettings.update`) and is shown on screen as is.
  Future<PowerSettings> savePowerSettings({
    required int idleShutdownMinutes,
    required int batteryWarnPercent,
    required int batteryStopPercent,
  }) async {
    try {
      final map = await _control
          .invokeMethod<Map<Object?, Object?>>('savePowerSettings', {
            'idleShutdownMinutes': idleShutdownMinutes,
            'batteryWarnPercent': batteryWarnPercent,
            'batteryStopPercent': batteryStopPercent,
          });
      return map == null ? PowerSettings.fallback : PowerSettings.fromMap(map);
    } on PlatformException catch (e) {
      if (e.code == 'invalidSettings') {
        throw InvalidSettingsException(
          e.message ?? 'Settings could not be saved',
        );
      }
      rethrow;
    }
  }

  Future<EngineState> resetUsage() async {
    final map = await _control.invokeMethod<Map<Object?, Object?>>(
      'resetUsage',
    );
    return map == null ? EngineState.initial : EngineState.fromMap(map);
  }

  /// Bytes per day for the Usage tab. Pulled when the tab is shown, not polled.
  Future<UsageHistory> usageHistory() async => UsageHistory.fromList(
    await _control.invokeMethod<List<Object?>>('getUsageHistory'),
  );

  /// Deletes the day history; the running total counter is not touched.
  Future<UsageHistory> clearUsageHistory() async => UsageHistory.fromList(
    await _control.invokeMethod<List<Object?>>('clearUsageHistory'),
  );

  // --- Devices tab: each call answers with a fresh `getState` ---

  Future<EngineState> blockClient(String ip) => _clientCall('blockClient', ip);

  Future<EngineState> unblockClient(String ip) =>
      _clientCall('unblockClient', ip);

  /// Removes a device that has left from the list.
  Future<EngineState> forgetClient(String ip) =>
      _clientCall('forgetClient', ip);

  /// Looks for devices on the network, including those not using the proxy.
  Future<void> scanDevices() => _control.invokeMethod<void>('scanDevices');

  /// A blank [name] removes the name.
  Future<EngineState> renameClient(String ip, String name) =>
      _clientCall('renameClient', ip, name: name);

  Future<EngineState> _clientCall(
    String method,
    String ip, {
    String? name,
  }) async {
    final map = await _control.invokeMethod<Map<Object?, Object?>>(method, {
      'ip': ip,
      'name': ?name,
    });
    return map == null ? EngineState.initial : EngineState.fromMap(map);
  }

  // --- permission flow (§4.5: a single permission, NEARBY_WIFI_DEVICES) ---
  //
  // A bridge is used instead of a Flutter package: for one permission that would have
  // brought a 10-package dependency tree and a compileSdk 37 requirement.

  Future<PermissionStatus> permissionStatus() async => PermissionStatus.parse(
    await _control.invokeMethod<String>('permissionStatus'),
  );

  /// Opens the system dialog and waits for it to close.
  Future<PermissionStatus> requestPermission() async => PermissionStatus.parse(
    await _control.invokeMethod<String>('requestPermission'),
  );

  Future<void> openAppSettings() =>
      _control.invokeMethod<void>('openAppSettings');

  // --- setup steps (§7 defense layer 2) ---
  //
  // State is read from **here**, not from the stream: the exemption is not event-driven,
  // and the screen asks by itself when the user returns from the system screen.

  Future<SetupStatus> setupStatus() async {
    final map = await _control.invokeMethod<Map<Object?, Object?>>(
      'setupStatus',
    );
    return map == null ? SetupStatus.unknown : SetupStatus.fromMap(map);
  }

  /// Opens the exemption dialog. Returns immediately — the result is read with
  /// [setupStatus] once the user comes back.
  Future<void> openBatteryExemption() =>
      _control.invokeMethod<void>('openBatteryExemption');

  /// Opens Samsung's device-care screen.
  ///
  /// If it returns `false`, that screen does not exist on this device and the app fell back
  /// to the app-details settings — the caller has to tell the user, otherwise they think the wrong screen opened.
  Future<bool> openAppSleepSettings() async =>
      await _control.invokeMethod<bool>('openAppSleepSettings') ?? false;

  /// The sheet was shown — it will not open by itself again.
  Future<void> markBatteryPromptShown() =>
      _control.invokeMethod<void>('markBatteryPromptShown');

  // --- fix buttons of the error cards (Step 1b) ---
  //
  // The app cannot toggle the radio (`setWifiEnabled` has been a no-op since Android 10); the
  // only right thing to do is take the user to the correct screen. The panel is a floating surface, the app is not left.

  Future<void> openWifiPanel() => _control.invokeMethod<void>('openWifiPanel');

  Future<void> openInternetPanel() =>
      _control.invokeMethod<void>('openInternetPanel');

  /// Theme preference: `system` | `light` | `dark`. Persistence is on the native side (`UiPrefs`).
  Future<ThemeMode> themeMode() async {
    final raw = await _control.invokeMethod<String>('getThemeMode');
    return _parseTheme(raw);
  }

  Future<void> setThemeMode(ThemeMode mode) =>
      _control.invokeMethod<String>('setThemeMode', {'mode': mode.name});

  static ThemeMode _parseTheme(String? raw) => switch (raw) {
    'light' => ThemeMode.light,
    'dark' => ThemeMode.dark,
    _ => ThemeMode.system,
  };

  /// One-time state query before the stream starts.
  Future<EngineState> currentState() async {
    final map = await _control.invokeMethod<Map<Object?, Object?>>('getState');
    return map == null ? EngineState.initial : EngineState.fromMap(map);
  }
}
