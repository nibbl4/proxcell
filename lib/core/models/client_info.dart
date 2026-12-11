/// One client device as the proxy sees it (`PeerTable.snapshot` on the Kotlin side).
library;

class ClientInfo {
  const ClientInfo({
    required this.ip,
    this.name,
    this.bytesUp = 0,
    this.bytesDown = 0,
    this.connections = 0,
    this.lastActive,
    this.connected = false,
    this.blocked = false,
  });

  final String ip;

  /// The name the user gave it; the phone cannot learn a laptop's own name (§4.3).
  final String? name;
  final int bytesUp;
  final int bytesDown;

  /// Open proxy connections right now.
  final int connections;
  final DateTime? lastActive;

  /// An open connection or traffic in the last five minutes.
  final bool connected;
  final bool blocked;

  int get totalBytes => bytesUp + bytesDown;

  String get label => (name == null || name!.isEmpty) ? ip : name!;

  static ClientInfo? fromMap(Object? raw) {
    if (raw is! Map) return null;
    final ip = raw['ip'];
    if (ip is! String || ip.isEmpty) return null;
    final last = (raw['lastActive'] as num?)?.toInt();
    return ClientInfo(
      ip: ip,
      name: raw['name'] as String?,
      bytesUp: (raw['bytesUp'] as num?)?.toInt() ?? 0,
      bytesDown: (raw['bytesDown'] as num?)?.toInt() ?? 0,
      connections: (raw['connections'] as num?)?.toInt() ?? 0,
      lastActive: last == null
          ? null
          : DateTime.fromMillisecondsSinceEpoch(last),
      connected: (raw['connected'] as bool?) ?? false,
      blocked: (raw['blocked'] as bool?) ?? false,
    );
  }

  static List<ClientInfo> listFrom(Object? raw) => [
    if (raw is List)
      for (final entry in raw) ?fromMap(entry),
  ];
}
