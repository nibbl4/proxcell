/// Kullanıcının kaydettiği ağ adı ve parolası + ekranın doğrulama için bildiği sınırlar.
///
/// Alan isimleri Kotlin tarafındaki `GroupSettings.toMap()` ile birebir eşleşmeli.
///
/// **Sınırlar neden Kotlin'den geliyor.** SSID'nin `DIRECT-` önekiyle başlaması Wi-Fi
/// Direct standardının şartı ve `WifiP2pConfig.setNetworkName` bunu doğruluyor; parolanın
/// 8-63 karakteri WPA2'nin. Kuralı dayatan taraf native olduğu için değerleri de o taraf
/// bildiriyor — ekranda ikinci bir kopya tutmak iki yerin ayrışmasına davetiye.
library;

class GroupSettings {
  const GroupSettings({
    required this.groupName,
    required this.passphrase,
    this.prefix = 'DIRECT-px-',
    this.maxNameLength = 20,
    this.minPassphraseLength = 8,
  });

  factory GroupSettings.fromMap(Map<Object?, Object?> map) => GroupSettings(
    groupName: (map['groupName'] as String?) ?? '',
    passphrase: (map['passphrase'] as String?) ?? '',
    prefix: (map['prefix'] as String?) ?? 'DIRECT-px-',
    maxNameLength: (map['maxNameLength'] as int?) ?? 20,
    minPassphraseLength: (map['minPassphraseLength'] as int?) ?? 8,
  );

  /// SSID'nin kullanıcıya ait kuyruğu — öneki değil.
  final String groupName;
  final String passphrase;

  /// Değiştirilemeyen SSID öneki; ekranda alanın solunda gösteriliyor.
  final String prefix;

  final int maxNameLength;
  final int minPassphraseLength;

  String get ssid => '$prefix$groupName';
}

/// Native taraf ad ya da parolayı reddetti. [message] doğrudan kullanıcıya gösterilir.
class InvalidSettingsException implements Exception {
  const InvalidSettingsException(this.message);

  final String message;

  @override
  String toString() => message;
}
