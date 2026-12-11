import 'package:flutter/material.dart';

import '../../core/bridge/native_bridge.dart';
import '../../core/models/group_settings.dart';
import '../../core/models/power_settings.dart';

/// Idle shutdown and battery thresholds — the second bottom sheet.
///
/// **Why a separate sheet, not a section of `GroupSettingsSheet`.** That sheet is a form
/// with a single Save button, and saving **re-forms the group**: the connected laptop
/// drops, and the sheet says so up front. A single Save button where half the fields drop
/// the laptop and half don't cannot be explained to the user.
///
/// **No text fields** — so the on-screen validation error path almost never arises (same
/// philosophy as the locked SSID prefix): the duration is picked from a set, the thresholds
/// come from sliders and their bounds come from the native side. The native validation
/// message is still shown — the `stop < warn` rule is the one thing the two sliders can
/// violate together.
Future<bool> showPowerSettingsSheet(
  BuildContext context,
  NativeBridge bridge,
  PowerSettings settings,
) async =>
    await showModalBottomSheet<bool>(
      context: context,
      showDragHandle: true,
      isScrollControlled: true,
      builder: (sheetContext) =>
          _PowerSettingsSheet(bridge: bridge, settings: settings),
    ) ??
    false;

class _PowerSettingsSheet extends StatefulWidget {
  const _PowerSettingsSheet({required this.bridge, required this.settings});

  final NativeBridge bridge;
  final PowerSettings settings;

  @override
  State<_PowerSettingsSheet> createState() => _PowerSettingsSheetState();
}

class _PowerSettingsSheetState extends State<_PowerSettingsSheet> {
  late int _idle = widget.settings.idleShutdownMinutes;
  late double _warn = widget.settings.batteryWarnPercent.toDouble();
  late double _stop = widget.settings.batteryStopPercent.toDouble();

  String? _error;
  bool _saving = false;

  void _clearError() {
    if (_error != null) _error = null;
  }

  Future<void> _save() async {
    setState(() {
      _saving = true;
      _error = null;
    });
    try {
      await widget.bridge.savePowerSettings(
        idleShutdownMinutes: _idle,
        batteryWarnPercent: _warn.round(),
        batteryStopPercent: _stop.round(),
      );
      if (mounted) Navigator.of(context).pop(true);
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
    final theme = Theme.of(context);
    final settings = widget.settings;
    return SafeArea(
      child: SingleChildScrollView(
        padding: const EdgeInsets.fromLTRB(24, 0, 24, 24),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Text(
              'Battery and idle shutdown',
              style: theme.textTheme.titleLarge,
            ),
            const SizedBox(height: 24),

            Text('Idle shutdown', style: theme.textTheme.titleSmall),
            const SizedBox(height: 8),
            // Pick from a set: a free-form number would open the door to an unusable value
            // such as "3 minutes", and the native side rejects it.
            SegmentedButton<int>(
              segments: [
                for (final choice in settings.idleChoices)
                  ButtonSegment<int>(
                    value: choice,
                    label: Text(choice == 0 ? 'Off' : '$choice min'),
                  ),
              ],
              selected: {_idle},
              showSelectedIcon: false,
              onSelectionChanged: _saving
                  ? null
                  : (selection) => setState(() {
                      _clearError();
                      _idle = selection.first;
                    }),
            ),
            const SizedBox(height: 8),
            Text(
              _idle == 0
                  ? 'The access point stays up even without traffic. This is the '
                        'biggest battery cost.'
                  : 'With no traffic the access point shuts down. A notification arrives 2 minutes '
                        'before it does. Idle SSH sessions are dropped too.',
              style: theme.textTheme.bodySmall,
            ),

            const SizedBox(height: 28),
            Text('Battery thresholds', style: theme.textTheme.titleSmall),
            const SizedBox(height: 4),
            _PercentSlider(
              label: 'Warning',
              value: _warn,
              min: settings.warnMin,
              max: settings.warnMax,
              enabled: !_saving,
              onChanged: (value) => setState(() {
                _clearError();
                _warn = value;
              }),
            ),
            _PercentSlider(
              label: 'Shutdown',
              value: _stop,
              min: settings.stopMin,
              max: settings.stopMax,
              enabled: !_saving,
              onChanged: (value) => setState(() {
                _clearError();
                _stop = value;
              }),
            ),
            const SizedBox(height: 8),
            Text(
              'These rules do not apply while charging and the battery is not really dropping — '
              'they apply if the battery keeps dropping while the phone feeds the laptop.',
              style: theme.textTheme.bodySmall,
            ),

            if (_error != null) ...[
              const SizedBox(height: 16),
              Text(_error!, style: TextStyle(color: theme.colorScheme.error)),
            ],

            const SizedBox(height: 24),
            Row(
              children: [
                Expanded(
                  child: OutlinedButton(
                    onPressed: _saving
                        ? null
                        : () => Navigator.of(context).pop(false),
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
          ],
        ),
      ),
    );
  }
}

/// Percentage slider; **the leftmost stop is "Off"**.
///
/// Zero lives inside the slider rather than behind a separate switch: two extra switches for
/// two thresholds would raise the sheet to four controls, and "off" is the natural end state of a threshold anyway.
class _PercentSlider extends StatelessWidget {
  const _PercentSlider({
    required this.label,
    required this.value,
    required this.min,
    required this.max,
    required this.enabled,
    required this.onChanged,
  });

  final String label;
  final double value;
  final int min;
  final int max;
  final bool enabled;
  final ValueChanged<double> onChanged;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    // **Step of 1 point, not 5.** A step of five broke when `min` was not a multiple of
    // five: on the 3-30 shutdown range `divisions` dropped to 6.4 and was rounded to 6,
    // and the stops landed on values like 3.33 / 8.67. A one-point grid is clean in every
    // range and still fine enough for picking a percentage.
    final sliderMin = (min - 1).toDouble();
    final off = value < min;
    final text = off ? 'Off' : '${value.round()}%';
    return Row(
      children: [
        SizedBox(
          width: 76,
          child: Text(label, style: theme.textTheme.bodyMedium),
        ),
        Expanded(
          child: Slider(
            // The off state sits one point left of min on the slider: two extra switches for two
            // thresholds would raise the sheet to four controls.
            value: off
                ? sliderMin
                : value.clamp(min.toDouble(), max.toDouble()),
            min: sliderMin,
            max: max.toDouble(),
            divisions: max - min + 1,
            label: text,
            onChanged: enabled ? (raw) => onChanged(raw < min ? 0 : raw) : null,
          ),
        ),
        SizedBox(
          width: 60,
          child: Text(
            text,
            textAlign: TextAlign.end,
            style: theme.textTheme.bodyMedium,
          ),
        ),
      ],
    );
  }
}
