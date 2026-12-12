import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../core/bridge/native_bridge.dart';
import '../../core/models/setup_status.dart';

/// Battery-exemption request — **a one-button bottom sheet.**
///
/// §7 defense layer 2 describes this as "not an optional setting, a setup step", and the
/// first version made it a full-screen setup page: the app opened onto it and the user ran
/// into two screens of text before seeing anything. That was rejected as too heavy.
///
/// **The layer stayed, the presentation changed.** The question is now asked at the right
/// moment: after the tunnel has really come up for the first time, i.e. once the user sees
/// what is being protected. It is shown once; if declined, a small card on the main screen
/// keeps reminding.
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
              'Keep the phone from sleeping the tunnel',
              textAlign: TextAlign.center,
              style: theme.textTheme.titleLarge,
            ),
            const SizedBox(height: 8),
            Text(
              'Once exempt from battery optimization, it keeps running with the '
              'screen off. Otherwise the phone may put the app to sleep and '
              'connected devices silently lose their internet.',
              textAlign: TextAlign.center,
              style: theme.textTheme.bodyMedium,
            ),
            const SizedBox(height: 24),
            FilledButton(
              onPressed: () {
                Navigator.of(context).pop();
                _call(context, bridge.openBatteryExemption);
              },
              child: const Text('Allow'),
            ),
            TextButton(
              onPressed: () => Navigator.of(context).pop(),
              child: const Text('Not now'),
            ),
            // The Samsung step is **secondary**: its state cannot be read (no public API), so
            // it is a link rather than a checkbox. It does not appear at all if the device lacks that screen.
            if (status.sleepScreenAvailable)
              TextButton(
                onPressed: () async {
                  Navigator.of(context).pop();
                  await _call(context, bridge.openAppSleepSettings);
                },
                child: const Text('Samsung sleep settings'),
              ),
          ],
        ),
      ),
    );
  }

  /// Without swallowing the bridge error, but without crashing the screen either.
  Future<void> _call(
    BuildContext context,
    Future<Object?> Function() action,
  ) async {
    final messenger = ScaffoldMessenger.of(context);
    try {
      await action();
    } on PlatformException catch (e) {
      messenger.showSnackBar(
        SnackBar(
          content: Text('Could not open the settings screen: ${e.message}'),
        ),
      );
    }
  }
}
