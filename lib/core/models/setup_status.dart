/// Pil muafiyetinin hali — §7 savunma katmanı 2.
///
/// Elle yazıldı, `freezed` yok (`engine_state.dart` ile aynı gerekçe).
/// Alan isimleri Kotlin tarafındaki `SetupGateway.Key` ile birebir.
class SetupStatus {
  const SetupStatus({
    this.batteryExempt = false,
    this.batteryPromptShown = false,
    this.sleepScreenAvailable = false,
  });

  /// Köprüden cevap gelene kadar geçerli olan varsayım.
  ///
  /// `batteryPromptShown` burada **true**: bilinmezken alt sayfayı açmak, cevap geç
  /// geldiği için kullanıcının önüne gereksiz bir sayfa atmak olurdu. Bir sonraki
  /// başlatmada gerçek değerle açılır.
  static const SetupStatus unknown = SetupStatus(batteryPromptShown: true);

  factory SetupStatus.fromMap(Map<Object?, Object?> map) => SetupStatus(
    batteryExempt: (map['batteryExempt'] as bool?) ?? false,
    batteryPromptShown: (map['batteryPromptShown'] as bool?) ?? false,
    sleepScreenAvailable: (map['sleepScreenAvailable'] as bool?) ?? false,
  );

  /// `PowerManager.isIgnoringBatteryOptimizations` — **okunan** durum.
  final bool batteryExempt;

  /// Alt sayfa daha önce gösterildi mi (ikinci kez rahatsız etmemek için).
  final bool batteryPromptShown;

  /// Samsung'un bakım ekranı bu cihazda açılabiliyor mu.
  final bool sleepScreenAvailable;

  /// Alt sayfa kendiliğinden açılmalı mı: muafiyet yok **ve** daha önce sorulmadı.
  bool get shouldPrompt => !batteryExempt && !batteryPromptShown;
}
