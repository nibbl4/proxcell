import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../core/bridge/native_bridge.dart';

/// İzni **tam gerektiği anda** ister — ARCHITECTURE.md §4.5'in tek izin yolu.
///
/// Eskiden bir `PermissionGate` vardı ve uygulamanın önünde duruyordu: kullanıcı daha
/// hiçbir şey görmeden bir açıklama ekranıyla karşılaşıyordu. Modern uygulamaların yolu
/// bu değil ve kullanıcı da bunu söyledi. İzin artık Başlat'a basıldığında isteniyor:
/// o noktada *niçin* istendiği zaten belli.
///
/// @return izin verildiyse `true` — çağıran ancak o zaman başlatıyor.
Future<bool> ensureNearbyPermission(
  BuildContext context,
  NativeBridge bridge,
) async {
  final messenger = ScaffoldMessenger.of(context);
  final PermissionStatus status;
  try {
    status = await bridge.requestPermission();
  } on PlatformException catch (e) {
    messenger.showSnackBar(
      SnackBar(content: Text('İzin istenemedi: ${e.message}')),
    );
    return false;
  }

  switch (status) {
    case PermissionStatus.granted:
      return true;

    case PermissionStatus.denied:
      messenger.showSnackBar(
        const SnackBar(
          content: Text(
            'Yakındaki cihazlar izni olmadan erişim noktası kurulamaz. '
            'Bu izin konum için kullanılmıyor.',
          ),
        ),
      );
      return false;

    // Kalıcı ret: sistem diyaloğu bir daha açılmıyor, tek çıkış ayarlar.
    case PermissionStatus.permanentlyDenied:
      messenger.showSnackBar(
        SnackBar(
          content: const Text('İzin kalıcı olarak reddedilmiş.'),
          action: SnackBarAction(
            label: 'Ayarlar',
            onPressed: bridge.openAppSettings,
          ),
          duration: const Duration(seconds: 6),
        ),
      );
      return false;
  }
}
