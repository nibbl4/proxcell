/// One client device as the proxy sees it (`PeerTable.snapshot` on the Kotlin side).
library;

class ClientInfo {
  const ClientInfo({
    required this.ip,
    this.name,
    this.hostname,
    this.bytesUp = 0,
    this.bytesDown = 0,
    this.connections = 0,
    this.lastActive,
    this.connected = false,
    this.blocked = false,
    this.usesProxy = true,
  });

  final String ip;

  /// The name the user gave it.
  final String? name;

  /// The name the device reported itself (mDNS on Apple/Linux, NetBIOS on Windows).
  final String? hostname;
  final int bytesUp;
  final int bytesDown;

  /// Open proxy connections right now.
  final int connections;
  final DateTime? lastActive;

  /// An open connection or traffic in the last five minutes.
  final bool connected;
  final bool blocked;

  /// False for a device that is on the network but has moved nothing through the proxy.
  final bool usesProxy;

  int get totalBytes => bytesUp + bytesDown;

  /// The user's name wins, then the device's own, then the IP.
  String get label => switch ((name, hostname)) {
    (final n?, _) when n.isNotEmpty => n,
    (_, final h?) when h.isNotEmpty => h,
    _ => ip,
  };

  /// Whether [label] is a name rather than the bare IP.
  bool get hasName => label != ip;

  static ClientInfo? fromMap(Object? raw) {
    if (raw is! Map) return null;
    final ip = raw['ip'];
    if (ip is! String || ip.isEmpty) return null;
    final last = (raw['lastActive'] as num?)?.toInt();
    return ClientInfo(
      ip: ip,
      name: raw['name'] as String?,
      hostname: raw['hostname'] as String?,
      bytesUp: (raw['bytesUp'] as num?)?.toInt() ?? 0,
      bytesDown: (raw['bytesDown'] as num?)?.toInt() ?? 0,
      connections: (raw['connections'] as num?)?.toInt() ?? 0,
      lastActive: last == null
          ? null
          : DateTime.fromMillisecondsSinceEpoch(last),
      connected: (raw['connected'] as bool?) ?? false,
      blocked: (raw['blocked'] as bool?) ?? false,
      usesProxy: (raw['usesProxy'] as bool?) ?? true,
    );
  }

  static List<ClientInfo> listFrom(Object? raw) => [
    if (raw is List)
      for (final entry in raw) ?fromMap(entry),
  ];
}
