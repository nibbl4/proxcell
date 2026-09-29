import 'package:flutter/material.dart';

import 'core/bridge/native_bridge.dart';
import 'core/models/engine_state.dart';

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
    home: const BridgeProbeScreen(),
  );
}

/// GEÇİCİ — Adım 2'ye ait. Adım 4'te gerçek kontrol ekranı gelince silinecek.
///
/// Tek işi köprünün iki yönünü de gözle doğrulatmak: butona basınca komut
/// aşağı iniyor mu, durum yukarı akıp ekrana düşüyor mu.
class BridgeProbeScreen extends StatefulWidget {
  const BridgeProbeScreen({super.key});

  @override
  State<BridgeProbeScreen> createState() => _BridgeProbeScreenState();
}

class _BridgeProbeScreenState extends State<BridgeProbeScreen> {
  final NativeBridge _bridge = NativeBridge();

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Köprü testi — Adım 2')),
      body: StreamBuilder<EngineState>(
        stream: _bridge.state,
        initialData: EngineState.initial,
        builder: (context, snapshot) {
          if (snapshot.hasError) {
            return _Message('Akış hatası:\n${snapshot.error}');
          }
          final state = snapshot.data ?? EngineState.initial;
          return Padding(
            padding: const EdgeInsets.all(24),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Text(
                  state.status.name.toUpperCase(),
                  style: Theme.of(context).textTheme.headlineSmall,
                ),
                const SizedBox(height: 16),
                Text(state.toString()),
                const Spacer(),
                FilledButton(
                  onPressed: state.isBusy ? null : _bridge.startGroup,
                  child: const Text('Başlat'),
                ),
                const SizedBox(height: 8),
                OutlinedButton(
                  onPressed: _bridge.stopGroup,
                  child: const Text('Durdur'),
                ),
              ],
            ),
          );
        },
      ),
    );
  }
}

class _Message extends StatelessWidget {
  const _Message(this.text);

  final String text;

  @override
  Widget build(BuildContext context) =>
      Center(child: Padding(padding: const EdgeInsets.all(24), child: Text(text)));
}
