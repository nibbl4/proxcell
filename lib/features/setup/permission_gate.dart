import 'package:flutter/material.dart';

import '../../core/bridge/native_bridge.dart';

/// İzin verilene kadar [child]'ı göstermeyen kapı.
///
/// ARCHITECTURE.md §4.5: tek izin yolu — `NEARBY_WIFI_DEVICES`, `neverForLocation`
/// bayrağıyla. `ACCESS_FINE_LOCATION` dalı yok, olmayacak.
///
/// Bu izin olmadan uygulama hiçbir şey yapamaz; yumuşak geçiş yok. Kalıcı ret
/// durumunda kullanıcı sistem ayarlarına yönlendirilir.
///
/// İzin köprü üzerinden isteniyor, Flutter paketiyle değil: `permission_handler`
/// tek izin için 10 paket ve compileSdk 37 zorunluluğu getiriyordu.
class PermissionGate extends StatefulWidget {
  const PermissionGate({required this.child, super.key});

  final Widget child;

  @override
  State<PermissionGate> createState() => _PermissionGateState();
}

enum _Gate { checking, granted, denied, permanentlyDenied }

class _PermissionGateState extends State<PermissionGate>
    with WidgetsBindingObserver {
  final NativeBridge _bridge = NativeBridge();

  _Gate _gate = _Gate.checking;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _check();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  /// Kullanıcı ayarlardan izni verip geri dönebilir — o yüzden her dönüşte
  /// yeniden bakılıyor.
  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed && _gate != _Gate.granted) _check();
  }

  Future<void> _check() async => _apply(await _bridge.permissionStatus());

  Future<void> _request() async => _apply(await _bridge.requestPermission());

  void _apply(PermissionStatus status) => _set(switch (status) {
    PermissionStatus.granted => _Gate.granted,
    PermissionStatus.permanentlyDenied => _Gate.permanentlyDenied,
    PermissionStatus.denied => _Gate.denied,
  });

  void _set(_Gate gate) {
    if (mounted) setState(() => _gate = gate);
  }

  @override
  Widget build(BuildContext context) => switch (_gate) {
    _Gate.granted => widget.child,
    _Gate.checking => const Scaffold(
      body: Center(child: CircularProgressIndicator()),
    ),
    _Gate.denied => _Explain(
      body:
          'Yakındaki Wi-Fi cihazları izni olmadan erişim noktası kurulamaz.\n\n'
          'Bu izin konum bilgisi için kullanılmıyor — uygulama konumunu '
          'görmüyor.',
      actionLabel: 'İzin ver',
      onAction: _request,
    ),
    _Gate.permanentlyDenied => _Explain(
      body:
          'İzin kalıcı olarak reddedilmiş. Uygulama ayarlarından '
          '"Yakındaki cihazlar" iznini açman gerekiyor.',
      actionLabel: 'Ayarları aç',
      onAction: _bridge.openAppSettings,
    ),
  };
}

class _Explain extends StatelessWidget {
  const _Explain({
    required this.body,
    required this.actionLabel,
    required this.onAction,
  });

  final String body;
  final String actionLabel;
  final VoidCallback onAction;

  @override
  Widget build(BuildContext context) => Scaffold(
    body: SafeArea(
      child: Padding(
        padding: const EdgeInsets.all(28),
        child: Column(
          mainAxisAlignment: MainAxisAlignment.center,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Icon(
              Icons.wifi_tethering,
              size: 56,
              color: Theme.of(context).colorScheme.primary,
            ),
            const SizedBox(height: 24),
            Text(
              'Erişim noktası izni',
              textAlign: TextAlign.center,
              style: Theme.of(context).textTheme.headlineSmall,
            ),
            const SizedBox(height: 12),
            Text(
              body,
              textAlign: TextAlign.center,
              style: Theme.of(context).textTheme.bodyMedium,
            ),
            const SizedBox(height: 32),
            FilledButton(onPressed: onAction, child: Text(actionLabel)),
          ],
        ),
      ),
    ),
  );
}
