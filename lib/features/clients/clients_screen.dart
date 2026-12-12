import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../core/bridge/native_bridge.dart';
import '../../core/models/client_info.dart';
import '../../core/models/engine_state.dart';
import '../../core/models/rate_meter.dart';
import '../../shared/format.dart';
import '../../shared/theme/app_colors.dart';
import '../hotspot/group_settings_sheet.dart';

/// The devices using the tunnel in this session, with block and rename.
///
/// **The list is by IP, from the proxy** (§4.3): the P2P layer only knows MAC addresses and
/// the phone cannot learn a laptop's name, so the user can name a device instead.
///
/// It runs no timer of its own: [state] is fed by the control screen's heartbeat. Actions
/// answer with a fresh `getState`, which is written back into [state] so the row changes at once.
class ClientsScreen extends StatelessWidget {
  const ClientsScreen({super.key, required this.state, required this.rates});

  final ValueNotifier<EngineState?> state;
  final RateMeter rates;

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Devices')),
      body: SafeArea(
        child: ValueListenableBuilder<EngineState?>(
          valueListenable: state,
          builder: (context, current, _) {
            if (current == null || !current.isActive) {
              return const _Empty(
                icon: Icons.wifi_tethering_off_rounded,
                text: 'Start the hotspot to see devices',
              );
            }
            final clients = current.clients;
            if (clients.isEmpty) {
              return const _Empty(
                icon: Icons.laptop_rounded,
                text: 'No device found yet',
              );
            }
            return ListView.separated(
              padding: const EdgeInsets.symmetric(vertical: 8),
              itemCount: clients.length,
              separatorBuilder: (_, _) => const SizedBox(height: 2),
              itemBuilder: (context, i) => _ClientRow(
                client: clients[i],
                rate: rates.of(clients[i].ip),
                onTap: () => _openActions(context, clients[i]),
              ),
            );
          },
        ),
      ),
    );
  }

  Future<void> _openActions(BuildContext context, ClientInfo client) async {
    final action = await showModalBottomSheet<_Action>(
      context: context,
      showDragHandle: true,
      builder: (context) => _ActionsSheet(client: client),
    );
    if (action == null || !context.mounted) return;
    final bridge = NativeBridge();
    try {
      switch (action) {
        case _Action.rename:
          final name = await _askName(context, client);
          if (name == null) return;
          state.value = await bridge.renameClient(client.ip, name);
        case _Action.block:
          state.value = await bridge.blockClient(client.ip);
          if (context.mounted) _say(context, '${client.label} blocked');
        case _Action.unblock:
          state.value = await bridge.unblockClient(client.ip);
          if (context.mounted) _say(context, '${client.label} unblocked');
        case _Action.changePassword:
          await _changePassword(context, bridge);
        case _Action.forget:
          state.value = await bridge.forgetClient(client.ip);
          if (context.mounted) _say(context, '${client.label} removed');
      }
    } on PlatformException catch (e) {
      if (context.mounted) _say(context, 'Could not do that: ${e.message}');
    }
  }

  Future<String?> _askName(BuildContext context, ClientInfo client) {
    final controller = TextEditingController(text: client.name ?? '');
    return showDialog<String>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('Name this device'),
        content: TextField(
          controller: controller,
          autofocus: true,
          maxLength: 40,
          decoration: InputDecoration(hintText: client.hostname ?? client.ip),
          onSubmitted: (v) => Navigator.pop(context, v),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context),
            child: const Text('Cancel'),
          ),
          TextButton(
            onPressed: () => Navigator.pop(context, controller.text),
            child: const Text('Save'),
          ),
        ],
      ),
    );
  }

  /// The way to remove a device for good: the P2P API cannot kick one client, a new password can.
  Future<void> _changePassword(
    BuildContext context,
    NativeBridge bridge,
  ) async {
    final settings = await bridge.settings();
    final power = await bridge.powerSettings();
    if (!context.mounted) return;
    final result = await showModalBottomSheet<GroupSheetResult>(
      context: context,
      isScrollControlled: true,
      builder: (_) => GroupSettingsSheet(
        settings: settings,
        bridge: bridge,
        groupLive: state.value?.isActive ?? false,
        powerSummary: power.summary,
      ),
    );
    if (result == GroupSheetResult.saved && context.mounted) {
      _say(context, 'Saved — re-forming the group');
    }
  }

  static void _say(BuildContext context, String message) {
    ScaffoldMessenger.of(context)
      ..hideCurrentSnackBar()
      ..showSnackBar(SnackBar(content: Text(message)));
  }
}

enum _Action { rename, block, unblock, changePassword, forget }

class _ClientRow extends StatelessWidget {
  const _ClientRow({
    required this.client,
    required this.rate,
    required this.onTap,
  });

  final ClientInfo client;
  final Rate rate;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = context.appColors;
    // Green: using the tunnel. Amber: on the network, no proxy. Grey: left. Red: blocked.
    final String status;
    final Color color;
    if (client.blocked) {
      status = 'Blocked';
      color = theme.colorScheme.error;
    } else if (!client.connected) {
      status = 'Left ${_ago(client.lastActive)}';
      color = theme.colorScheme.outline;
    } else if (!client.usesProxy) {
      status = 'No proxy, no internet';
      color = colors.warning;
    } else {
      status = switch (client.connections) {
        0 => 'Idle',
        1 => '1 connection',
        final n => '$n connections',
      };
      color = colors.success;
    }
    return ListTile(
      onTap: onTap,
      contentPadding: const EdgeInsets.symmetric(horizontal: 20),
      leading: Icon(
        client.blocked
            ? Icons.block_rounded
            : client.usesProxy
            ? Icons.laptop_rounded
            : Icons.devices_other_rounded,
        color: color,
      ),
      title: Text(client.label),
      subtitle: Text.rich(
        TextSpan(
          children: [
            if (client.hasName) TextSpan(text: '${client.ip} · '),
            TextSpan(
              text: status,
              style: TextStyle(color: color),
            ),
          ],
        ),
        style: theme.textTheme.bodySmall,
      ),
      trailing: !client.usesProxy
          ? null
          : Column(
              mainAxisAlignment: MainAxisAlignment.center,
              crossAxisAlignment: CrossAxisAlignment.end,
              children: [
                Text(
                  formatBytes(client.totalBytes),
                  style: theme.textTheme.titleSmall,
                ),
                Text(
                  rate.isZero
                      ? '↑ ${formatBytes(client.bytesUp)}'
                      : '↓ ${formatRate(rate.down)}',
                  style: theme.textTheme.bodySmall,
                ),
              ],
            ),
    );
  }

  static String _ago(DateTime? when) {
    if (when == null) return '';
    final minutes = DateTime.now().difference(when).inMinutes;
    if (minutes < 60) return '$minutes min ago';
    return '${minutes ~/ 60} h ago';
  }
}

class _ActionsSheet extends StatelessWidget {
  const _ActionsSheet({required this.client});

  final ClientInfo client;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return SafeArea(
      child: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(24, 0, 24, 8),
            child: Text(client.label, style: theme.textTheme.titleMedium),
          ),
          ListTile(
            leading: const Icon(Icons.edit_outlined),
            title: const Text('Rename'),
            onTap: () => Navigator.pop(context, _Action.rename),
          ),
          if (client.blocked) ...[
            ListTile(
              leading: const Icon(Icons.check_circle_outline_rounded),
              title: const Text('Unblock'),
              onTap: () => Navigator.pop(context, _Action.unblock),
            ),
            ListTile(
              leading: const Icon(Icons.key_rounded),
              title: const Text('Change the network password'),
              subtitle: const Text('Removes it for good'),
              onTap: () => Navigator.pop(context, _Action.changePassword),
            ),
          ] else if (client.usesProxy)
            // Without the proxy there is nothing to block: it has no internet anyway.
            ListTile(
              leading: Icon(
                Icons.block_rounded,
                color: theme.colorScheme.error,
              ),
              title: Text(
                'Block',
                style: TextStyle(color: theme.colorScheme.error),
              ),
              subtitle: const Text('Until the hotspot stops'),
              onTap: () => Navigator.pop(context, _Action.block),
            ),
          // Only for a device that has left: one with open connections is still here.
          if (!client.connected && !client.blocked)
            ListTile(
              leading: const Icon(Icons.delete_outline_rounded),
              title: const Text('Remove from list'),
              onTap: () => Navigator.pop(context, _Action.forget),
            ),
          const SizedBox(height: 8),
        ],
      ),
    );
  }
}

class _Empty extends StatelessWidget {
  const _Empty({required this.icon, required this.text});

  final IconData icon;
  final String text;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Center(
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Icon(icon, size: 40, color: theme.colorScheme.onSurfaceVariant),
          const SizedBox(height: 12),
          Text(text, style: theme.textTheme.titleMedium),
        ],
      ),
    );
  }
}
