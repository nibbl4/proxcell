import 'package:flutter/material.dart';

import 'features/hotspot/hotspot_screen.dart';
import 'features/setup/permission_gate.dart';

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
    home: const PermissionGate(child: HotspotScreen()),
  );
}
