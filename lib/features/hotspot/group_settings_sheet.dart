import 'package:flutter/material.dart';

import '../../core/bridge/native_bridge.dart';
import '../../core/models/group_settings.dart';
import '../../shared/theme/app_theme.dart';

/// Form for editing the network name and password.
///
/// **Validation is not done here.** The side that enforces the rules is `WifiP2pConfig`
/// (the `DIRECT-` SSID prefix, the 32-byte limit, WPA2's 8-63 characters); keeping a copy
/// of the rule on screen means the two places drift apart over time. The form only gives
/// the field the length limit, the native side makes the decision and the message comes back here.
///
/// Saving **re-forms the group** (the SSID or password of a live group cannot be
/// changed), so the connected laptop drops. The user must read this before pressing.
/// How the sheet was closed.
///
/// `bool` was not enough: the sheet now has a third exit (switching to power settings) and
/// folding it into the same value as "saved" would make the caller show the wrong snackbar.
enum GroupSheetResult {
  /// Name/password saved; if the group is up, it is being re-formed.
  saved,

  /// Dismissed, or the sheet was swiped away.
  dismissed,

  /// The user wants to go to the battery/idle settings.
  openPower,
}

class GroupSettingsSheet extends StatefulWidget {
  const GroupSettingsSheet({
    required this.settings,
    required this.bridge,
    required this.groupLive,
    required this.powerSummary,
    super.key,
  });

  final GroupSettings settings;
  final NativeBridge bridge;

  /// Whether the group is up right now — the warning text depends on it.
  final bool groupLive;

  /// One-line summary of the power policy (`PowerSettings.summary`).
  ///
  /// Shown in the bottom row: the user sees the idle shutdown time and the battery thresholds
  /// **without opening anything**. This is the balance between making the settings discoverable
  /// and the "no wall of text" preference.
  final String powerSummary;

  @override
  State<GroupSettingsSheet> createState() => _GroupSettingsSheetState();
}

class _GroupSettingsSheetState extends State<GroupSettingsSheet> {
  late final TextEditingController _name = TextEditingController(
    text: widget.settings.groupName,
  );
  late final TextEditingController _pass = TextEditingController(
    text: widget.settings.passphrase,
  );

  late String _band = widget.settings.band;

  String? _error;
  bool _saving = false;

  /// When the user starts typing the rejection message goes away: an old error left
  /// under a corrected field reads as "still invalid".
  void _clearError() {
    if (_error != null) setState(() => _error = null);
  }

  @override
  void dispose() {
    _name.dispose();
    _pass.dispose();
    super.dispose();
  }

  Future<void> _save() async {
    setState(() {
      _saving = true;
      _error = null;
    });
    try {
      await widget.bridge.saveSettings(
        groupName: _name.text,
        passphrase: _pass.text,
        band: _band,
      );
      if (mounted) Navigator.of(context).pop(GroupSheetResult.saved);
    } on InvalidSettingsException catch (e) {
      setState(() {
        _error = e.message;
        _saving = false;
      });
    } catch (e) {
      setState(() {
        _error = 'Could not save: $e';
        _saving = false;
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Padding(
      // So the form does not shift when the keyboard opens.
      padding: EdgeInsets.fromLTRB(
        20,
        20,
        20,
        20 + MediaQuery.viewInsetsOf(context).bottom,
      ),
      // With the keyboard open the screen is not enough: the content must be able to scroll, otherwise the bottom row overflows.
      child: SingleChildScrollView(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Text(
              'Network settings',
              style: Theme.of(context).textTheme.titleLarge,
            ),
            const SizedBox(height: 20),
            TextField(
              controller: _name,
              onChanged: (_) => _clearError(),
              maxLength: widget.settings.maxNameLength,
              textCapitalization: TextCapitalization.none,
              autocorrect: false,
              decoration: InputDecoration(
                labelText: 'Network name',
                // The prefix cannot be changed and sits to the left of the field: the user
                // cannot type an SSID that cannot be saved, so the error path never arises.
                prefixText: widget.settings.prefix,
                border: const OutlineInputBorder(),
                helperText: 'The network name other devices will see',
              ),
            ),
            const SizedBox(height: 12),
            TextField(
              controller: _pass,
              onChanged: (_) => _clearError(),
              autocorrect: false,
              enableSuggestions: false,
              style: const TextStyle(
                fontFamily: AppTheme.mono,
                letterSpacing: 1.2,
              ),
              decoration: InputDecoration(
                labelText: 'Password',
                border: const OutlineInputBorder(),
                helperText:
                    'At least ${widget.settings.minPassphraseLength} characters',
              ),
            ),
            const SizedBox(height: 16),
            SegmentedButton<String>(
              segments: const [
                ButtonSegment(value: 'auto', label: Text('Auto')),
                ButtonSegment(value: '5', label: Text('5 GHz')),
                ButtonSegment(value: '2.4', label: Text('2.4 GHz')),
              ],
              selected: {_band},
              onSelectionChanged: _saving
                  ? null
                  : (selected) => setState(() => _band = selected.first),
            ),
            const SizedBox(height: 6),
            Text(
              "Pick 2.4 GHz if a device can't see the network.",
              style: Theme.of(context).textTheme.bodySmall,
            ),
            if (_error != null) ...[
              const SizedBox(height: 12),
              Text(_error!, style: TextStyle(color: scheme.error)),
            ],
            const SizedBox(height: 16),
            Text(
              widget.groupLive
                  ? 'Saving re-forms the group with the new settings: '
                        'connected devices drop and have to reconnect.'
                  : 'The new values take effect on the next start.',
              style: Theme.of(context).textTheme.bodySmall,
            ),
            const SizedBox(height: 20),
            Row(
              children: [
                Expanded(
                  child: OutlinedButton(
                    onPressed: _saving
                        ? null
                        : () => Navigator.of(
                            context,
                          ).pop(GroupSheetResult.dismissed),
                    child: const Text('Cancel'),
                  ),
                ),
                const SizedBox(width: 12),
                Expanded(
                  child: FilledButton(
                    onPressed: _saving ? null : _save,
                    child: Text(_saving ? 'Saving…' : 'Save'),
                  ),
                ),
              ],
            ),
            const Divider(height: 32),
            // Power settings are on a separate sheet: Save here re-forms the group, there it
            // does not. Folding the two into one button could not be explained to the user.
            InkWell(
              onTap: _saving
                  ? null
                  : () => Navigator.of(context).pop(GroupSheetResult.openPower),
              borderRadius: BorderRadius.circular(12),
              child: Padding(
                padding: const EdgeInsets.symmetric(
                  vertical: 12,
                  horizontal: 4,
                ),
                child: Row(
                  children: [
                    Icon(
                      Icons.battery_saver_outlined,
                      size: 20,
                      color: scheme.primary,
                    ),
                    const SizedBox(width: 12),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          const Text('Battery and idle shutdown'),
                          Text(
                            widget.powerSummary,
                            style: Theme.of(context).textTheme.bodySmall,
                          ),
                        ],
                      ),
                    ),
                    const Icon(Icons.chevron_right),
                  ],
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}
