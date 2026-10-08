import 'package:flutter/material.dart';

import 'features/hotspot/hotspot_screen.dart';
import 'features/setup/permission_gate.dart';
import 'features/setup/setup_steps_screen.dart';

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
    // Kapı sırası: izin **bloklar** (§4.5 — izin yoksa grup hiç kurulamıyor), kurulum
    // adımları yalnız bir kez öne çıkar (§7 savunma katmanı 2 — proxy muafiyetsiz de
    // çalışıyor, sadece öldürülmeye açık kalıyor).
    home: const PermissionGate(child: SetupGate(child: HotspotScreen())),
  );
}
