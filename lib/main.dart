import 'package:flutter/material.dart';

import 'features/hotspot/hotspot_screen.dart';

void main() => runApp(const ProxcellApp());

class ProxcellApp extends StatelessWidget {
  const ProxcellApp({super.key});

  @override
  Widget build(BuildContext context) => MaterialApp(
    title: 'Proxcell',
    debugShowCheckedModeBanner: false,
    theme: ThemeData(
      colorScheme: ColorScheme.fromSeed(seedColor: const Color(0xFF2F6FED)),
    ),
    // **Kapı yok.** Uygulama doğrudan kontrol ekranına açılıyor: izin Başlat'a
    // basılınca isteniyor (`ensureNearbyPermission`), pil muafiyeti ilk başarılı
    // başlatmadan sonra alt sayfayla soruluyor. Önceki sürümde ikisi de birer tam
    // ekran kapıydı ve kullanıcı daha hiçbir şey görmeden iki ekran metin okuyordu.
    home: const HotspotScreen(),
  );
}
