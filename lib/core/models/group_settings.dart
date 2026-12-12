/// The network name and password the user saved, plus the limits the screen knows for validation.
///
/// Field names must match `GroupSettings.toMap()` on the Kotlin side one to one.
///
/// **Why the limits come from Kotlin.** An SSID starting with the `DIRECT-` prefix is a
/// Wi-Fi Direct standard requirement and `WifiP2pConfig.setNetworkName` enforces it; a
/// password of 8-63 characters is a WPA2 requirement. Since the native side enforces the
/// rule, it also reports the values; keeping a second copy on screen would invite the two
/// places to drift apart.
library;

class GroupSettings {
  const GroupSettings({
    required this.groupName,
    required this.passphrase,
    this.band = '5',
    this.prefix = 'DIRECT-px-',
    this.maxNameLength = 20,
    this.minPassphraseLength = 8,
  });

  factory GroupSettings.fromMap(Map<Object?, Object?> map) => GroupSettings(
    groupName: (map['groupName'] as String?) ?? '',
    passphrase: (map['passphrase'] as String?) ?? '',
    band: (map['band'] as String?) ?? '5',
    prefix: (map['prefix'] as String?) ?? 'DIRECT-px-',
    maxNameLength: (map['maxNameLength'] as int?) ?? 20,
    minPassphraseLength: (map['minPassphraseLength'] as int?) ?? 8,
  );

  /// The user-owned tail of the SSID, not the prefix.
  final String groupName;
  final String passphrase;

  /// Requested Wi-Fi band: `auto`, `5` or `2.4` (`WifiBand.key` on the Kotlin side).
  final String band;

  /// The fixed SSID prefix; shown to the left of the field.
  final String prefix;

  final int maxNameLength;
  final int minPassphraseLength;

  String get ssid => '$prefix$groupName';
}

/// The native side rejected the name or password. [message] is shown to the user as is.
class InvalidSettingsException implements Exception {
  const InvalidSettingsException(this.message);

  final String message;

  @override
  String toString() => message;
}
