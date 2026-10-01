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
                  if (state.isActive) ...[
                    const SizedBox(height: 12),
                    _ProxyCard(state: state),
                  ],
                  if (state.status == EngineStatus.failed)
                    _ErrorCard(message: state.errorMessage),
                  const Spacer(),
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

/// Tünel hazır mı — ve hazır değilse **neden**.
///
/// ARCHITECTURE.md §7 uygulamanın işini "sessiz başarısızlığı önlemek" diye tanımlıyor:
/// proxy ölünce dizüstü internetini kaybeder ama kullanıcı anında anlamaz. Aşama 2'nin
/// o borcu ödediği yer bu kart.
///
/// Üç koşulun hepsi gerekiyor (`isTunnelReady`): grup ayakta + dinleyici açık +
/// hücresel referans geçerli. Biri düştüyse kart hangisi olduğunu söylüyor — "çalışmıyor"
/// demek teşhis değil.
class _ProxyCard extends StatelessWidget {
  const _ProxyCard({required this.state});

  final EngineState state;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final ready = state.isTunnelReady;
    final fault = _fault;

    return Card(
      color: ready ? null : scheme.errorContainer,
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(
                  ready ? Icons.vpn_lock_rounded : Icons.error_outline_rounded,
                  size: 18,
                  color: ready ? null : scheme.onErrorContainer,
                ),
                const SizedBox(width: 8),
                Text(
                  ready ? 'Tünel hazır' : 'Tünel hazır değil',
                  style: Theme.of(context).textTheme.titleSmall?.copyWith(
                    color: ready ? null : scheme.onErrorContainer,
                  ),
                ),
              ],
            ),
            const SizedBox(height: 12),
            if (ready)
              // Dizüstüne elle girilecek satır. Adres ve port ikisi de köprüden
              // geliyor, hardcode değil.
              _CopyRow(
                label: 'SOCKS5 proxy',
                value: '${state.ownerAddress}:${state.proxyPort}',
                mono: true,
              )
            else
              Text(
                fault,
                style: TextStyle(color: scheme.onErrorContainer),
              ),
            const SizedBox(height: 12),
            Text(
              ready
                  // §6: proxy ayarlanmadan internet gelmemesi doğru davranış.
                  // Yazılmazsa regresyon gibi okunur.
                  ? 'Dizüstünde sistem SOCKS ayarına bu adresi gir. '
                        'Proxy ayarlanmadan internet gelmez.'
                  : 'Bu haldeyken dizüstü internete çıkamaz.',
              style: Theme.of(context).textTheme.bodySmall?.copyWith(
                color: ready ? null : scheme.onErrorContainer,
              ),
            ),
          ],
        ),
      ),
    );
  }

  /// Üç koşuldan **hangisi** düştü. Sıra teşhis sırası: dinleyici yoksa hücresel
  /// referansın durumu zaten önemsiz.
  String get _fault {
    if (state.proxyStatus == ProxyStatus.failed) {
      return 'Dinleyici açılamadı: ${state.proxyErrorMessage ?? "bilinmeyen hata"}';
    }
    if (state.proxyStatus != ProxyStatus.listening) {
      return 'Dinleyici henüz açık değil.';
    }
    if (!state.cellularReady) {
      // cellularInterface'in asıl işi bu satır: "internet çalışmıyor"u adb kablosu
      // olmadan, ekranda okunabilir bir şeye çeviriyor (§4.4).
      return 'Hücresel ağ yok — dış bağlantılar açılamıyor.'
          '${state.cellularInterface == null ? "" : " Arayüz: ${state.cellularInterface}."}';
    }
    return 'Grup ayakta değil.';
  }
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
