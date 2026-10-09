import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../core/bridge/native_bridge.dart';
import '../../core/models/setup_status.dart';

/// Pil muafiyeti isteği — **tek düğmelik alt sayfa.**
///
/// §7 savunma katmanı 2 bunu "opsiyonel ayar değil, kurulum adımı" diye yazıyor ve
/// ilk sürümde tam ekran bir kurulum sayfası olarak yapılmıştı: uygulama ona açılıyordu,
/// kullanıcı daha hiçbir şey görmeden iki ekran dolusu metinle karşılaşıyordu. Kullanıcı
/// bunu reddetti ("indirdiğim vpnler daha modern ve kolay") ve haklıydı.
///
/// **Katman durdu, sunum değişti.** Soru artık doğru anda soruluyor: tünel ilk kez
/// gerçekten ayağa kalktıktan sonra, yani kullanıcı neyi koruduğunu gördüğünde. Bir kez
/// gösteriliyor; reddedilirse ana ekranda küçük bir kart hatırlatmaya devam ediyor.
Future<void> showBatterySheet(
  BuildContext context,
  NativeBridge bridge,
  SetupStatus status,
) => showModalBottomSheet<void>(
  context: context,
  showDragHandle: true,
  builder: (sheetContext) => _BatterySheet(bridge: bridge, status: status),
);

class _BatterySheet extends StatelessWidget {
  const _BatterySheet({required this.bridge, required this.status});

  final NativeBridge bridge;
  final SetupStatus status;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return SafeArea(
      child: Padding(
        padding: const EdgeInsets.fromLTRB(24, 0, 24, 24),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Icon(
              Icons.battery_saver_outlined,
              size: 40,
              color: theme.colorScheme.primary,
            ),
            const SizedBox(height: 16),
            Text(
              'Telefon tüneli uyutmasın',
              textAlign: TextAlign.center,
              style: theme.textTheme.titleLarge,
            ),
            const SizedBox(height: 8),
            Text(
              'Pil optimizasyonundan muaf tutulursa ekran kapalıyken de '
              'çalışmaya devam eder. Yoksa telefon uygulamayı uyutabilir ve '
              'dizüstü internetini sessizce kaybeder.',
              textAlign: TextAlign.center,
              style: theme.textTheme.bodyMedium,
            ),
            const SizedBox(height: 24),
            FilledButton(
              onPressed: () {
                Navigator.of(context).pop();
                _call(context, bridge.openBatteryExemption);
              },
              child: const Text('İzin ver'),
            ),
            TextButton(
              onPressed: () => Navigator.of(context).pop(),
              child: const Text('Sonra'),
            ),
            // Samsung adımı **ikincil**: durumu okunamıyor (public API yok), o yüzden
            // onay kutusu değil yalnız bir bağlantı. Cihazda o ekran yoksa hiç çıkmıyor.
            if (status.sleepScreenAvailable)
              TextButton(
                onPressed: () async {
                  Navigator.of(context).pop();
                  await _call(context, bridge.openAppSleepSettings);
                },
                child: const Text('Samsung uyku ayarları'),
              ),
          ],
        ),
      ),
    );
  }

  /// Köprü hatasını yutmadan, ama ekranı da çökertmeden.
  Future<void> _call(
    BuildContext context,
    Future<Object?> Function() action,
  ) async {
    final messenger = ScaffoldMessenger.of(context);
    try {
      await action();
    } on PlatformException catch (e) {
      messenger.showSnackBar(
        SnackBar(content: Text('Ayar ekranı açılamadı: ${e.message}')),
      );
    }
  }
}
