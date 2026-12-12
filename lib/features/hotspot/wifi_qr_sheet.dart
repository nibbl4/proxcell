import 'package:flutter/material.dart';
import 'package:qr_flutter/qr_flutter.dart';

import '../../core/models/wifi_qr.dart';

/// The network as a QR code, so a phone or tablet joins without typing the password.
Future<void> showWifiQrSheet(
  BuildContext context, {
  required String ssid,
  required String passphrase,
  String? proxy,
}) {
  return showModalBottomSheet<void>(
    context: context,
    showDragHandle: true,
    isScrollControlled: true,
    builder: (context) {
      final theme = Theme.of(context);
      return SafeArea(
        child: SingleChildScrollView(
          padding: const EdgeInsets.fromLTRB(20, 0, 20, 24),
          child: Column(
            children: [
              Text(ssid, style: theme.textTheme.titleMedium),
              const SizedBox(height: 16),
              // Always dark on white: many cameras cannot read an inverted code.
              DecoratedBox(
                decoration: BoxDecoration(
                  color: Colors.white,
                  borderRadius: BorderRadius.circular(16),
                ),
                child: QrImageView(
                  data: wifiQrPayload(ssid: ssid, passphrase: passphrase),
                  size: 240,
                  padding: const EdgeInsets.all(16),
                ),
              ),
              const SizedBox(height: 16),
              Text(
                'Scan with a camera to join the network.',
                style: theme.textTheme.bodyMedium,
              ),
              if (proxy != null) ...[
                const SizedBox(height: 4),
                Text(
                  'Then set the automatic proxy to $proxy',
                  textAlign: TextAlign.center,
                  style: theme.textTheme.bodySmall,
                ),
              ],
            ],
          ),
        ),
      );
    },
  );
}
