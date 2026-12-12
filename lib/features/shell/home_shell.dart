import 'package:flutter/material.dart';

import '../../core/models/engine_state.dart';
import '../../core/models/rate_meter.dart';
import '../clients/clients_screen.dart';
import '../hotspot/hotspot_screen.dart';
import '../usage/usage_screen.dart';

/// The bottom navigation around the app's screens.
///
/// The control screen stays the first tab and the app still opens straight onto it (no gate).
/// An `IndexedStack` keeps every tab alive, so the control screen's heartbeat and state stream
/// are not torn down when the user looks at another tab.
class HomeShell extends StatefulWidget {
  const HomeShell({super.key, required this.themeMode, this.onThemeMode});

  final ThemeMode themeMode;
  final ValueChanged<ThemeMode>? onThemeMode;

  @override
  State<HomeShell> createState() => _HomeShellState();
}

class _HomeShellState extends State<HomeShell> {
  int _index = 0;

  /// The latest heartbeat (`getState`), shared with the Devices tab — one timer for the app.
  final ValueNotifier<EngineState?> _latest = ValueNotifier(null);

  /// Fed by the heartbeat; both live-speed readouts read it.
  final RateMeter _rates = RateMeter();

  @override
  void dispose() {
    _latest.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      body: IndexedStack(
        index: _index,
        children: [
          HotspotScreen(
            themeMode: widget.themeMode,
            onThemeMode: widget.onThemeMode,
            rates: _rates,
            onPoll: (state) => _latest.value = state,
          ),
          ClientsScreen(state: _latest, rates: _rates),
          UsageScreen(visible: _index == 2),
        ],
      ),
      bottomNavigationBar: NavigationBar(
        selectedIndex: _index,
        onDestinationSelected: (i) => setState(() => _index = i),
        destinations: const [
          NavigationDestination(
            icon: Icon(Icons.wifi_tethering_rounded),
            label: 'Hotspot',
          ),
          NavigationDestination(
            icon: Icon(Icons.devices_rounded),
            label: 'Devices',
          ),
          NavigationDestination(
            icon: Icon(Icons.bar_chart_rounded),
            label: 'Usage',
          ),
        ],
      ),
    );
  }
}
