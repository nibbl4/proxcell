import 'package:flutter/material.dart';

import 'features/hotspot/hotspot_screen.dart';
import 'features/setup/permission_gate.dart';

void main() => runApp(const NetShareApp());

class NetShareApp extends StatelessWidget {
  const NetShareApp({super.key});

  @override
  Widget build(BuildContext context) => MaterialApp(
    title: 'NetShare',
    debugShowCheckedModeBanner: false,
    theme: ThemeData(
      colorScheme: ColorScheme.fromSeed(seedColor: const Color(0xFF2F6FED)),
    ),
    home: const PermissionGate(child: HotspotScreen()),
  );
}
