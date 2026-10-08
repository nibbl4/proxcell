/// §7 savunma katmanı 2'nin iki kurulum adımının hali.
///
/// Elle yazıldı, `freezed` yok — `engine_state.dart` ile aynı gerekçe (model sayısı
/// Aşama 5'te artınca). Alan isimleri Kotlin tarafındaki `SetupGateway.Key` ile birebir.
///
/// **İki alan, iki ayrı güven seviyesi.** [batteryExempt] sistemden okunuyor, yani
/// gerçek. [sleepStepDone] yalnızca kullanıcının "yaptım" dediğinin kaydı: Samsung'un
/// uygulama uyku listesi için public API yok. Ekran ikisini aynı görünümde göstermiyor —
/// doğrulanamayan adımı doğrulanmış gibi çizmek §7'nin sessiz başarısızlığı olurdu.
class SetupStatus {
  const SetupStatus({
    this.batteryExempt = false,
    this.sleepStepDone = false,
    this.setupSeen = false,
    this.sleepScreenAvailable = false,
  });

  /// Köprüden cevap gelene kadar geçerli olan varsayım: hiçbir adım yapılmadı.
  static const SetupStatus unknown = SetupStatus();

  factory SetupStatus.fromMap(Map<Object?, Object?> map) => SetupStatus(
    batteryExempt: (map['batteryExempt'] as bool?) ?? false,
    sleepStepDone: (map['sleepStepDone'] as bool?) ?? false,
    setupSeen: (map['setupSeen'] as bool?) ?? false,
    sleepScreenAvailable: (map['sleepScreenAvailable'] as bool?) ?? false,
  );

  /// `PowerManager.isIgnoringBatteryOptimizations` — **okunan** durum.
  final bool batteryExempt;

  /// Kullanıcının onayı — doğrulama değil.
  final bool sleepStepDone;

  /// Kurulum ekranı bir kez görüldü mü; ilk açılış kapısının tek ölçütü.
  final bool setupSeen;

  /// Samsung'un bakım ekranı bu cihazda açılabiliyor mu (metin buna göre değişiyor).
  final bool sleepScreenAvailable;

  bool get complete => batteryExempt && sleepStepDone;
}
