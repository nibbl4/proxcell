/// State of the battery exemption — §7 defense layer 2.
///
/// Hand-written, no `freezed` (same reasoning as `engine_state.dart`).
/// Field names match `SetupGateway.Key` on the Kotlin side one to one.
class SetupStatus {
  const SetupStatus({
    this.batteryExempt = false,
    this.batteryPromptShown = false,
    this.sleepScreenAvailable = false,
  });

  /// Assumption that holds until the bridge replies.
  ///
  /// `batteryPromptShown` is **true** here: opening the sheet while the value is unknown
  /// would throw an unnecessary sheet at the user because the reply arrived late. It opens
  /// with the real value on the next start.
  static const SetupStatus unknown = SetupStatus(batteryPromptShown: true);

  factory SetupStatus.fromMap(Map<Object?, Object?> map) => SetupStatus(
    batteryExempt: (map['batteryExempt'] as bool?) ?? false,
    batteryPromptShown: (map['batteryPromptShown'] as bool?) ?? false,
    sleepScreenAvailable: (map['sleepScreenAvailable'] as bool?) ?? false,
  );

  /// `PowerManager.isIgnoringBatteryOptimizations` — the **read** state.
  final bool batteryExempt;

  /// Whether the sheet was shown before (so the user is not bothered a second time).
  final bool batteryPromptShown;

  /// Whether Samsung's device-care screen can be opened on this device.
  final bool sleepScreenAvailable;

  /// Whether the sheet should open by itself: no exemption **and** not asked before.
  bool get shouldPrompt => !batteryExempt && !batteryPromptShown;
}
