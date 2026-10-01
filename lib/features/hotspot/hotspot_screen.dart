import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../core/bridge/native_bridge.dart';
import '../../core/models/engine_state.dart';

/// Aşama 1'in kontrol ekranı: başlat/durdur + bağlantı bilgileri.
///
/// İstemci listesi, hız ve veri sayacı Aşama 5'e ait — o veriler proxy
/// katmanından gelecek (ARCHITECTURE.md §4.3), henüz proxy yok.
class HotspotScreen extends StatefulWidget {
  const HotspotScreen({super.key});

  @override
  State<HotspotScreen> createState() => _HotspotScreenState();
}

class _HotspotScreenState extends State<HotspotScreen> {
  final NativeBridge _bridge = NativeBridge();

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Proxcell')),
      body: SafeArea(
        child: StreamBuilder<EngineState>(
          stream: _bridge.state,
          initialData: EngineState.initial,
          builder: (context, snapshot) {
            final state = snapshot.hasError
                ? EngineState.initial
                : (snapshot.data ?? EngineState.initial);
            return Padding(
              padding: const EdgeInsets.fromLTRB(20, 8, 20, 20),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  _StatusBadge(state: state),
                  const SizedBox(height: 20),
                  if (state.hasCredentials) _Credentials(state: state),
                  if (state.status == EngineStatus.failed)
                    _ErrorCard(message: state.errorMessage),
                  const Spacer(),
                  const _NoInternetNote(),
                  const SizedBox(height: 8),
                  _DebugProbeButton(bridge: _bridge),
                  const SizedBox(height: 16),
                  _Actions(state: state, bridge: _bridge),
                ],
              ),
            );
          },
        ),
      ),
    );
  }
}

class _StatusBadge extends StatelessWidget {
  const _StatusBadge({required this.state});

  final EngineState state;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final (label, color, icon) = switch (state.status) {
      EngineStatus.idle => ('Kapalı', scheme.outline, Icons.wifi_tethering_off),
      EngineStatus.starting => (
        'Kuruluyor…',
        scheme.tertiary,
        Icons.wifi_tethering,
      ),
      EngineStatus.active => ('Yayında', scheme.primary, Icons.wifi_tethering),
      EngineStatus.failed => ('Hata', scheme.error, Icons.error_outline),
    };

    return Row(
      children: [
        Icon(icon, color: color, size: 32),
        const SizedBox(width: 12),
        Expanded(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                label,
                style: Theme.of(
                  context,
                ).textTheme.titleLarge?.copyWith(color: color),
              ),
              if (state.isActive)
                Text(
                  state.connectedDeviceCount == 0
                      ? 'Bağlı cihaz yok'
                      : '${state.connectedDeviceCount} cihaz bağlı',
                  style: Theme.of(context).textTheme.bodySmall,
                ),
            ],
          ),
        ),
      ],
    );
  }
}

/// SSID ve parola — dizüstünü bağlamak için gereken her şey.
class _Credentials extends StatelessWidget {
  const _Credentials({required this.state});

  final EngineState state;

  @override
  Widget build(BuildContext context) {
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            _CopyRow(label: 'Ağ adı', value: state.ssid!),
            const Divider(height: 24),
            _CopyRow(label: 'Parola', value: state.passphrase!, mono: true),
            if (state.ownerAddress != null) ...[
              const Divider(height: 24),
              _CopyRow(label: 'Telefon adresi', value: state.ownerAddress!),
            ],
            if (state.band != null) ...[
              const SizedBox(height: 12),
              Text(
                'Band: ${state.band}',
                style: Theme.of(context).textTheme.bodySmall,
              ),
            ],
          ],
        ),
      ),
    );
  }
}

class _CopyRow extends StatelessWidget {
  const _CopyRow({required this.label, required this.value, this.mono = false});

  final String label;
  final String value;
  final bool mono;

  @override
  Widget build(BuildContext context) {
    return InkWell(
      onTap: () async {
        await Clipboard.setData(ClipboardData(text: value));
        if (context.mounted) {
          ScaffoldMessenger.of(context).showSnackBar(
            SnackBar(
              content: Text('$label kopyalandı'),
              duration: const Duration(seconds: 2),
            ),
          );
        }
      },
      child: Row(
        children: [
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(label, style: Theme.of(context).textTheme.bodySmall),
                const SizedBox(height: 4),
                SelectableText(
                  value,
                  style: Theme.of(context).textTheme.titleMedium?.copyWith(
                    fontFamily: mono ? 'monospace' : null,
                    letterSpacing: mono ? 1.2 : null,
                  ),
                ),
              ],
            ),
          ),
          const Icon(Icons.copy_rounded, size: 18),
        ],
      ),
    );
  }
}

class _ErrorCard extends StatelessWidget {
  const _ErrorCard({this.message});

  final String? message;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Card(
      color: scheme.errorContainer,
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Text(
          message ?? 'Bilinmeyen hata',
          style: TextStyle(color: scheme.onErrorContainer),
        ),
      ),
    );
  }
}

/// Aşama 1'de internet gelmiyor — ve gelmemeli (§9). Bunu yazmazsak
/// "bozuk" sanılır.
class _NoInternetNote extends StatelessWidget {
  const _NoInternetNote();

  @override
  Widget build(BuildContext context) => Text(
    'Aşama 1: dizüstü bu ağa bağlanır ama internet gelmez. '
    'Trafiği taşıyacak proxy henüz yok.',
    textAlign: TextAlign.center,
    style: Theme.of(context).textTheme.bodySmall,
  );
}

/// GEÇİCİ — Aşama 2 / Adım 6'da silinecek.
///
/// §4.4 ölçümünü telefonda, adb kablosu olmadan almak için: sonuç ekranda görünür,
/// ekran görüntüsü PROGRESS.md'ye gider. Üç senaryo için ayrı ayrı çalıştırılır
/// (grup kapalı/açık × telefon bir AP'ye bağlı/değil).
class _DebugProbeButton extends StatefulWidget {
  const _DebugProbeButton({required this.bridge});

  final NativeBridge bridge;

  @override
  State<_DebugProbeButton> createState() => _DebugProbeButtonState();
}

class _DebugProbeButtonState extends State<_DebugProbeButton> {
  bool _running = false;

  Future<void> _run() async {
    setState(() => _running = true);
    Map<Object?, Object?> result;
    try {
      result = await widget.bridge.debugProbeCellular();
    } on PlatformException catch (e) {
      result = {'fatal': '${e.code}: ${e.message}'};
    } finally {
      if (mounted) setState(() => _running = false);
    }
    if (!mounted) return;
    await showDialog<void>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('§4.4 probu'),
        content: SingleChildScrollView(
          child: SelectableText(
            result.entries.map((e) => '${e.key}: ${e.value}').join('\n'),
            style: const TextStyle(fontFamily: 'monospace', fontSize: 12),
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(context).pop(),
            child: const Text('Kapat'),
          ),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) => TextButton.icon(
    onPressed: _running ? null : _run,
    icon: const Icon(Icons.network_check_rounded, size: 18),
    label: Text(_running ? 'Ölçülüyor…' : 'Hücresel mühürlemeyi ölç (geçici)'),
  );
}

class _Actions extends StatelessWidget {
  const _Actions({required this.state, required this.bridge});

  final EngineState state;
  final NativeBridge bridge;

  @override
  Widget build(BuildContext context) {
    if (state.isActive) {
      return OutlinedButton.icon(
        onPressed: bridge.stopGroup,
        icon: const Icon(Icons.stop_rounded),
        label: const Text('Durdur'),
      );
    }
    return FilledButton.icon(
      onPressed: state.isBusy ? null : bridge.startGroup,
      icon: const Icon(Icons.play_arrow_rounded),
      label: Text(state.isBusy ? 'Kuruluyor…' : 'Erişim noktasını başlat'),
    );
  }
}
