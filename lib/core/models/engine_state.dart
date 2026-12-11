/// The engine's single state model.
///
/// Hand-written, without `freezed`: Stage 1 has a single model, and three packages plus
/// a code-generation step are too heavy for that. Once the model count grows (Stage 5,
/// the client list) it will move to `freezed`.
///
/// Field names must match `Channels.StateKey` on the Kotlin side one to one.
library;

import 'client_info.dart';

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

/// Counterpart of `Channels.ErrorCode` on the Kotlin side.
///
/// **Why a code, when a message would do.** The screen attaches a *fix button* to each
/// error and has to know which button. Parsing the message text would be fragile: the
/// text varies per user, the code does not.
enum EngineErrorCode {
  /// The Wi-Fi radio is off. Starting continues by itself once it is turned on (2 min window).
  wifiOff,

  /// `createGroup` returned BUSY but Wi-Fi is on. Fix: toggle the radio off and on.
  busy,

  /// `NEARBY_WIFI_DEVICES` is missing (§4.5). Fix: app settings.
  permission,

  /// The device does not support Wi-Fi Direct. **No fix** — no button either.
  unsupported,

  /// The P2P channel dropped. Fix: Start again.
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

/// Counterpart of `Channels.CloseCode` on the Kotlin side — **why** the tunnel closed by itself.
///
/// **Why separate from [EngineErrorCode].** Idle shutdown and the battery threshold are
/// not errors but enforced policies: the screen shows them as a gray "Stopped" rather
/// than a red "Error", with the reason written underneath. The contract of
/// `EngineErrorCode` also says "every code carries a fix button" — here the fix is already
/// the screen's primary button (Start), and a second button would be noise.
enum EngineCloseCode {
  /// The no-traffic threshold elapsed (the most effective optimization item of §7).
  idleShutdown,

  /// Battery dropped below the shutdown threshold.
  batteryLow,

  /// The user stopped it or it was never started — there is no reason sentence either.
  none;

  static EngineCloseCode parse(Object? raw) => switch (raw) {
    'idleShutdown' => EngineCloseCode.idleShutdown,
    'batteryLow' => EngineCloseCode.batteryLow,
    _ => EngineCloseCode.none,
  };
}

/// Counterpart of `Channels.ProxyStatus` on the Kotlin side — the `ProxyState` subtypes.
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
    this.clientCount = 0,
    this.clients = const [],
  });

  /// Assumption that holds until the first state arrives from the bridge.
  static const EngineState initial = EngineState(status: EngineStatus.idle);

  /// Kotlin `Long` → Dart `int`: `StandardMessageCodec` carries int64, so
  /// `as int?` is correct — there is no need to go through `num`.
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
    clientCount: (map['clientCount'] as int?) ?? 0,
    clients: ClientInfo.listFrom(map['clients']),
  );

  final EngineStatus status;

  /// Name of the network while the group is up. Starts with `DIRECT-`.
  final String? ssid;
  final String? passphrase;

  /// Address of the group owner — in practice `192.168.49.1`, but not assumed:
  /// on the Kotlin side it is read from `WifiP2pInfo.groupOwnerAddress`. This is
  /// the address the proxy binds to in Stage 2 (ARCHITECTURE.md §2).
  final String? ownerAddress;

  /// Number of connected devices as reported by the P2P layer. It gives no IPs — that
  /// information comes from the proxy layer (§4.3).
  final int connectedDeviceCount;

  /// Band the group was formed on: `5GHz`, `auto`. For measurement — §7 prefers
  /// 5 GHz but it cannot be formed on every device.
  final String? band;

  final String? errorMessage;

  /// Machine-readable counterpart of [errorMessage] — the screen's fix button looks at this.
  final EngineErrorCode errorCode;

  /// Why the tunnel closed by itself; **null** if the user stopped it.
  ///
  /// `status` is `idle` again — the group really is gone, so the state does not lie. This
  /// field only answers "why is it gone" and is shown in the screen's `idle` branch.
  final String? closeReason;

  /// Machine-readable counterpart of [closeReason].
  final EngineCloseCode closeCode;

  // --- proxy layer (Stage 2 / Step 6) ---

  final ProxyStatus proxyStatus;

  /// Port being listened on — null when not `listening`. Not hard-coded: the ceiling and
  /// the port are Kotlin's decision, the screen just reports it.
  final int? proxyPort;

  /// HTTP proxy port. **If null, the port could not be opened** (another app may hold it)
  /// and the proxy works over SOCKS5 only — the screen has to say so (§7).
  final int? proxyHttpPort;
  final String? proxyErrorMessage;

  /// Whether the cellular network reference is valid (ARCHITECTURE.md §4.4).
  ///
  /// While this is `false` the group may be up and the proxy listening, but no outbound
  /// connection can be opened — exactly the "silent failure" of §7.
  final bool cellularReady;

  /// Something like `rmnet0`. For diagnostics: it makes "the internet doesn't work"
  /// visible on screen without an adb cable.
  final String? cellularInterface;

  // --- counters: carried by `getState` only ---
  //
  // The state stream does not carry them (§7, "sparse UI updates"): they change
  // thousands of times during a page load. Every one reads as 0 in an event from the
  // stream, so the screen feeds them **not from the stream** but from a timer that
  // calls `getState` periodically (`_UsageCard`) and keeps the last known value.

  final int activeConnections;
  final int bytesUp;
  final int bytesDown;

  /// Bytes carried since this `start()`. Unlike the proxy counters, it is not reset
  /// when the group is re-formed (settings change, address change).
  final int sessionUp;
  final int sessionDown;

  /// Bytes carried since installation — persistent, in `SharedPreferences`. It survives
  /// the process dying; resetting it is up to the user.
  final int totalUp;
  final int totalDown;

  /// Battery percentage; **-1 = unreadable or the engine never ticked.**
  ///
  /// It comes the same way as the counters (`getState`): if the battery level were
  /// pushed event-driven, every percentage change would publish the whole state and wake
  /// Flutter. On the native side sampling happens once a minute, on the service's tick.
  final int batteryLevel;
  final bool batteryCharging;

  /// Battery warning sentence; **null means no warning.**
  ///
  /// The native side produces the text (`BatteryPolicy.note`) because it knows the
  /// threshold and the "charging but battery still dropping" rule. Having the screen
  /// fetch the threshold separately and compare would keep a copy of the rule in two places.
  final String? batteryWarning;

  /// Devices using the proxy (open connection or traffic in the last 5 minutes), counted
  /// by IP at the proxy layer — what the notification shows.
  final int clientCount;

  /// The session's devices for the Devices tab; **only on `getState`**, empty on the stream.
  final List<ClientInfo> clients;

  int get sessionBytes => sessionUp + sessionDown;
  int get totalBytes => totalUp + totalDown;

  bool get isActive => status == EngineStatus.active;
  bool get isBusy => status == EngineStatus.starting;

  /// Whether the group is up and the shareable information is complete.
  bool get hasCredentials => ssid != null && passphrase != null;

  /// The state in which the laptop can really reach the internet — **all** three conditions.
  ///
  /// Group up + listener open is not enough: without a cellular reference every outbound
  /// socket is rejected with `REP 0x03`. The screen's "ready" depends on this triple.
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
