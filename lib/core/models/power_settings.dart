/// Idle shutdown time and battery thresholds, plus the limits the screen needs.
///
/// Field names must match `PowerSettings.toMap()` on the Kotlin side one to one.
///
/// **Why the limits come from Kotlin.** Same reasoning as `GroupSettings`: the side that
/// enforces the rule is the source of truth. Here the rule is a design decision rather
/// than a standard (the [idleChoices] set, the range of the thresholds), but the drift
/// risk is the same: a second copy on screen means the two places diverge over time.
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

  /// Assumption that holds until the bridge replies — Kotlin's defaults.
  static const PowerSettings fallback = PowerSettings(
    idleShutdownMinutes: 15,
    batteryWarnPercent: 20,
    batteryStopPercent: 10,
  );

  /// After how many minutes without traffic the tunnel shuts down; **0 = off**.
  final int idleShutdownMinutes;

  /// At which battery percentage a warning is given; **0 = off**.
  final int batteryWarnPercent;

  /// At which battery percentage the tunnel shuts itself down; **0 = off**.
  final int batteryStopPercent;

  /// Selectable idle durations. Free-form numbers are not accepted — that is why a
  /// `SegmentedButton` is used instead of a text field.
  final List<int> idleChoices;

  final int warnMin;
  final int warnMax;
  final int stopMin;
  final int stopMax;

  bool get idleEnabled => idleShutdownMinutes > 0;
  bool get warnEnabled => batteryWarnPercent > 0;
  bool get stopEnabled => batteryStopPercent > 0;

  /// The single line that makes the policy visible without opening the settings sheet.
  String get summary {
    final idle = idleEnabled ? '$idleShutdownMinutes min' : 'no idle shutdown';
    final warn = warnEnabled ? '%$batteryWarnPercent' : '—';
    final stop = stopEnabled ? '%$batteryStopPercent' : '—';
    return '$idle · $warn / $stop';
  }
}
