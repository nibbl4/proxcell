/// Boşta kapanma süresi ve pil eşikleri + ekranın ihtiyaç duyduğu sınırlar.
///
/// Alan isimleri Kotlin tarafındaki `PowerSettings.toMap()` ile birebir eşleşmeli.
///
/// **Sınırlar niçin Kotlin'den geliyor.** `GroupSettings` ile aynı gerekçe: kuralı
/// dayatan taraf bilginin kaynağıdır. Burada kural bir standart değil bir tasarım
/// kararı ([idleChoices] kümesi, eşiklerin aralığı), ama ayrışma riski aynı — ekranda
/// ikinci bir kopya tutmak iki yerin zamanla farklılaşması demek.
library;

class PowerSettings {
  const PowerSettings({
    required this.idleShutdownMinutes,
    required this.batteryWarnPercent,
    required this.batteryStopPercent,
    this.idleChoices = const [0, 10, 15, 30],
    this.warnMin = 5,
    this.warnMax = 50,
    this.stopMin = 3,
    this.stopMax = 30,
  });

  factory PowerSettings.fromMap(Map<Object?, Object?> map) => PowerSettings(
    idleShutdownMinutes: (map['idleShutdownMinutes'] as int?) ?? 15,
    batteryWarnPercent: (map['batteryWarnPercent'] as int?) ?? 20,
    batteryStopPercent: (map['batteryStopPercent'] as int?) ?? 10,
    idleChoices:
        (map['idleChoices'] as List<Object?>?)
            ?.whereType<int>()
            .toList(growable: false) ??
        const [0, 10, 15, 30],
    warnMin: (map['warnMin'] as int?) ?? 5,
    warnMax: (map['warnMax'] as int?) ?? 50,
    stopMin: (map['stopMin'] as int?) ?? 3,
    stopMax: (map['stopMax'] as int?) ?? 30,
  );

  /// Köprüden cevap gelene kadar geçerli olan varsayım — Kotlin'in varsayılanları.
  static const PowerSettings fallback = PowerSettings(
    idleShutdownMinutes: 15,
    batteryWarnPercent: 20,
    batteryStopPercent: 10,
  );

  /// Kaç dakika trafiksizlikten sonra tünel kapanıyor; **0 = kapalı**.
  final int idleShutdownMinutes;

  /// Hangi pil yüzdesinde uyarı veriliyor; **0 = kapalı**.
  final int batteryWarnPercent;

  /// Hangi pil yüzdesinde tünel kendiliğinden kapanıyor; **0 = kapalı**.
  final int batteryStopPercent;

  /// Seçilebilir boşta süreleri. Serbest sayı kabul edilmiyor — metin alanı yerine
  /// `SegmentedButton` kullanılmasının sebebi bu.
  final List<int> idleChoices;

  final int warnMin;
  final int warnMax;
  final int stopMin;
  final int stopMax;

  bool get idleEnabled => idleShutdownMinutes > 0;
  bool get warnEnabled => batteryWarnPercent > 0;
  bool get stopEnabled => batteryStopPercent > 0;

  /// Ayar sayfasını açmadan politikayı görünür kılan tek satır.
  String get summary {
    final idle = idleEnabled ? '$idleShutdownMinutes dk' : 'boşta kapanma yok';
    final warn = warnEnabled ? '%$batteryWarnPercent' : '—';
    final stop = stopEnabled ? '%$batteryStopPercent' : '—';
    return '$idle · $warn / $stop';
  }
}
