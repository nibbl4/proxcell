import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../core/bridge/native_bridge.dart';

/// Asks for the permission **exactly when it is needed** — the single-permission path of ARCHITECTURE.md §4.5.
///
/// There used to be a `PermissionGate` standing in front of the app: the user ran into an
/// explanation screen before seeing anything. That is not how modern apps do it. The
/// permission is now requested when Start is pressed: at that point *why* it is asked is already clear.
///
/// @return `true` if granted — only then does the caller start.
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
      SnackBar(content: Text('Could not request the permission: ${e.message}')),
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
            'An access point cannot be created without the Nearby devices permission. '
            'This permission is not used for location.',
          ),
        ),
      );
      return false;

    // Permanent denial: the system dialog never opens again, the only way out is settings.
    case PermissionStatus.permanentlyDenied:
      messenger.showSnackBar(
        SnackBar(
          content: const Text('The permission was permanently denied.'),
          action: SnackBarAction(
            label: 'Settings',
            onPressed: bridge.openAppSettings,
          ),
          duration: const Duration(seconds: 6),
        ),
      );
      return false;
  }
}
