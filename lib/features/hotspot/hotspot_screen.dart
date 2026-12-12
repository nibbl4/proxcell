import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../core/bridge/native_bridge.dart';
import '../../core/models/engine_state.dart';
import '../../core/models/group_settings.dart';
import '../../core/models/power_settings.dart';
import '../../core/models/rate_meter.dart';
import '../../core/models/setup_status.dart';
import '../../shared/format.dart';
import '../../shared/theme/app_colors.dart';
import '../../shared/theme/app_theme.dart';
import '../../shared/wordmark.dart';
import '../power/power_settings_sheet.dart';
import '../setup/battery_sheet.dart';
import '../setup/permission_prompt.dart';
import 'group_settings_sheet.dart';
import 'wifi_qr_sheet.dart';

/// The control screen (first tab): status, start/stop, connection details, data counter.
///
/// **Rebuilt for a lighter first-run experience.** The previous version greeted the user
/// with two gates (a permission screen, a setup page) and the main screen itself was a
/// top-to-bottom stack of cards — judged as dated and heavier than comparable VPN apps.
/// The new layout answers that feedback:
///
/// - **No gates.** The app opens straight onto this screen; the permission is requested
///   when Start is pressed, and the battery exemption is asked in a bottom sheet after
///   the first successful start.
/// - **The answer at a glance.** A large status indicator at the top and a single primary
///   button below it; detail cards appear only when they are meaningful.
/// - **Diagnostics did not disappear.** When the tunnel is not ready, *which* condition
///   failed and, if there is one, its fix button stay in the same place (§7: preventing
///   silent failure).
///
/// **There are two data paths and they must not be mixed (§3, §7).** The state stream is
/// event-driven and sparse. The byte counters are **not** on the stream — they change
/// thousands of times during a page load; they are pulled with [_pollUsage] and only
/// while the screen is in the foreground.
class HotspotScreen extends StatefulWidget {
  const HotspotScreen({
    super.key,
    this.themeMode = ThemeMode.system,
    this.onThemeMode,
    this.onPoll,
    this.rates,
  });

  /// Current value of the theme picker and the callback invoked when it changes (owned by `main.dart`).
  final ThemeMode themeMode;
  final ValueChanged<ThemeMode>? onThemeMode;

  /// Every heartbeat result is handed up, so other tabs (Devices) read the same `getState`
  /// instead of running a second timer.
  final ValueChanged<EngineState>? onPoll;

  /// Sampled on every heartbeat for the live speed; shared with the Devices tab.
  final RateMeter? rates;

  @override
  State<HotspotScreen> createState() => _HotspotScreenState();
}

class _HotspotScreenState extends State<HotspotScreen>
    with WidgetsBindingObserver {
  final NativeBridge _bridge = NativeBridge();

  Timer? _poll;

  late final RateMeter _rates = widget.rates ?? RateMeter();

  /// Time base for [_rates].
  final Stopwatch _clock = Stopwatch()..start();

  /// Latest state from `getState` — **for the counters only**. In the state coming from the
  /// stream the byte fields are 0, so the screen reads them from here; mixing the two would
  /// make the counter drop to zero and flicker on every event.
  EngineState? _usage;

  SetupStatus _setup = SetupStatus.unknown;

  /// Last read power settings — for the settings sheet's initial values and for the
  /// summary row at the bottom of `GroupSettingsSheet`.
  ///
  /// **Not fed by the heartbeat**: the setting changes only when the user changes it, and
  /// polling it every second would not match §7's "sparse UI updates" item.
  PowerSettings _power = PowerSettings.fallback;

  /// Since when the group has been active — **only for the cellular hint's grace window.**
  ///
  /// `CellularBinder.start()` files a `requestNetwork` and the cellular network can arrive
  /// seconds later. In that window `cellularReady` is already `false`, so showing the
  /// "cellular data may be off" hint immediately would be a false alarm.
  DateTime? _activeSince;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _pollUsage();
    _loadSetup();
    _loadPower();
    _startPolling();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _poll?.cancel();
    super.dispose();
  }

  /// The heartbeat stops when the screen goes to the background: §7's battery discipline,
  /// and nobody is reading in the background anyway. Since the native side owns the persistent
  /// total, no data is lost meanwhile — the counter keeps running there.
  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _pollUsage();
      // The exemption is granted on a system screen: the card must go away when the user returns from there.
      _loadSetup();
      _startPolling();
    } else {
      _poll?.cancel();
      _poll = null;
    }
  }

  void _startPolling() {
    _poll?.cancel();
    _poll = Timer.periodic(_pollInterval, (_) => _pollUsage());
  }

  Future<void> _pollUsage() async {
    try {
      final state = await _bridge.currentState();
      if (!mounted) return;
      _rates.sample(state, _clock.elapsed);
      widget.onPoll?.call(state);
      setState(() {
        _usage = state;
        // The window is kept here, not in `build`: reading the clock in `build`
        // would be a side effect on painting.
        if (state.isActive) {
          _activeSince ??= DateTime.now();
        } else {
          _activeSince = null;
        }
      });
      // If the tunnel has really come up for the first time, ask for the exemption **now**: the user
      // has seen what is being protected.
      if (state.isActive) await _maybeAskBattery();
    } on PlatformException {
      // If the engine is not connected yet, pass silently: the next tick will try again.
    }
  }

  Future<void> _loadSetup() async {
    try {
      final setup = await _bridge.setupStatus();
      if (mounted) setState(() => _setup = setup);
    } on PlatformException {
      // If the bridge is not connected yet, pass silently.
    }
  }

  Future<void> _loadPower() async {
    try {
      final power = await _bridge.powerSettings();
      if (mounted) setState(() => _power = power);
    } on PlatformException {
      // If the bridge is not connected yet, pass silently; the defaults match Kotlin's.
    }
  }

  /// Battery and idle shutdown settings.
  ///
  /// Opened from two places, both inside the flow (no setup page): the summary row at the
  /// bottom of the network settings sheet and the battery warning row — so the user finds
  /// the setting where they see the problem. There is no new AppBar icon.
  Future<void> _openPower() async {
    final saved = await showPowerSettingsSheet(context, _bridge, _power);
    if (!mounted) return;
    await _loadPower();
    if (saved && mounted) _say('Power settings saved');
  }

  /// The sheet at most once. `markBatteryPromptShown` is written **before opening**: if it
  /// were written afterwards, a user who sends the app to the background without closing
  /// the sheet would get a second sheet on the next heartbeat.
  Future<void> _maybeAskBattery() async {
    if (!_setup.shouldPrompt || !mounted) return;
    setState(
      () => _setup = SetupStatus(
        batteryExempt: _setup.batteryExempt,
        batteryPromptShown: true,
        sleepScreenAvailable: _setup.sleepScreenAvailable,
      ),
    );
    try {
      await _bridge.markBatteryPromptShown();
    } on PlatformException {
      // Opening the sheet is right even if saving fails; the card keeps reminding anyway.
    }
    if (mounted) await showBatterySheet(context, _bridge, _setup);
  }

  /// Start — **the permission is requested here**, not at a gate in front of the app.
  Future<void> _start() async {
    if (!await ensureNearbyPermission(context, _bridge)) return;
    try {
      await _bridge.startGroup();
    } on PlatformException catch (e) {
      _say('Could not start: ${e.message}');
    }
  }

  Future<void> _stop() async {
    try {
      await _bridge.stopGroup();
    } on PlatformException catch (e) {
      _say('Could not stop: ${e.message}');
    }
  }

  Future<void> _openSettings(bool groupLive) async {
    final GroupSettings settings;
    try {
      settings = await _bridge.settings();
    } on PlatformException catch (e) {
      _say('Could not read settings: ${e.message}');
      return;
    }
    if (!mounted) return;
    final result = await showModalBottomSheet<GroupSheetResult>(
      context: context,
      isScrollControlled: true,
      builder: (_) => GroupSettingsSheet(
        settings: settings,
        bridge: _bridge,
        groupLive: groupLive,
        powerSummary: _power.summary,
      ),
    );
    if (!mounted) return;
    switch (result) {
      case GroupSheetResult.saved:
        _say(groupLive ? 'Saved — re-forming the group' : 'Saved');
      case GroupSheetResult.openPower:
        await _openPower();
      case GroupSheetResult.dismissed:
      case null:
        break;
    }
  }

  Future<void> _resetUsage() async {
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('Reset the data counter'),
        content: const Text(
          'The total carried since installation will be reset. This cannot be undone.',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(context).pop(false),
            child: const Text('Cancel'),
          ),
          FilledButton(
            onPressed: () => Navigator.of(context).pop(true),
            child: const Text('Reset'),
          ),
        ],
      ),
    );
    if (confirmed != true) return;
    try {
      // We take the reset state from the reply itself: waiting for the next tick would
      // show the old total on screen for two more seconds.
      final state = await _bridge.resetUsage();
      if (mounted) setState(() => _usage = state);
    } on PlatformException catch (e) {
      _say('Could not reset: ${e.message}');
    }
  }

  void _say(String message) {
    if (!mounted) return;
    ScaffoldMessenger.of(
      context,
    ).showSnackBar(SnackBar(content: Text(message)));
  }

  /// Has it waited long enough to show the cellular hint (see [_activeSince]).
  bool get _cellularSettled {
    final since = _activeSince;
    return since != null &&
        DateTime.now().difference(since) > const Duration(seconds: 5);
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        title: Wordmark(fontSize: 26, dotColor: context.appColors.success),
        actions: [
          if (widget.onThemeMode != null)
            PopupMenuButton<ThemeMode>(
              tooltip: 'Theme',
              icon: Icon(switch (widget.themeMode) {
                ThemeMode.light => Icons.light_mode_outlined,
                ThemeMode.dark => Icons.dark_mode_outlined,
                ThemeMode.system => Icons.brightness_auto_outlined,
              }),
              initialValue: widget.themeMode,
              onSelected: widget.onThemeMode,
              itemBuilder: (_) => const [
                PopupMenuItem(value: ThemeMode.system, child: Text('System')),
                PopupMenuItem(value: ThemeMode.light, child: Text('Light')),
                PopupMenuItem(value: ThemeMode.dark, child: Text('Dark')),
              ],
            ),
          IconButton(
            onPressed: () => _openSettings(_usage?.isActive ?? false),
            icon: const Icon(Icons.tune_rounded),
            tooltip: 'Network name and password',
          ),
        ],
      ),
      body: SafeArea(
        child: StreamBuilder<EngineState>(
          stream: _bridge.state,
          initialData: EngineState.initial,
          builder: (context, snapshot) {
            final state = snapshot.hasError
                ? EngineState.initial
                : (snapshot.data ?? EngineState.initial);
            return Padding(
              padding: const EdgeInsets.fromLTRB(20, 4, 20, 20),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  // Centered vertically when there is little content, scrolls when there
                  // is more: when `minHeight` equals the visible height the `Column` can
                  // distribute the space. In a plain `SingleChildScrollView` everything
                  // stuck to the top and half the screen stayed empty.
                  Expanded(
                    child: LayoutBuilder(
                      builder: (context, constraints) => SingleChildScrollView(
                        child: ConstrainedBox(
                          constraints: BoxConstraints(
                            minHeight: constraints.maxHeight,
                          ),
                          child: Column(
                            mainAxisAlignment: MainAxisAlignment.center,
                            crossAxisAlignment: CrossAxisAlignment.stretch,
                            children: [
                              _StatusHero(
                                state: state,
                                cellularSettled: _cellularSettled,
                                bridge: _bridge,
                              ),
                              if (state.isTunnelReady) ...[
                                const SizedBox(height: 12),
                                _SpeedRow(rate: _rates.total),
                              ],
                              if (state.isActive) ...[
                                const SizedBox(height: 20),
                                _ConnectionCard(state: state),
                              ],
                              if (state.isActive &&
                                  state.proxyStatus == ProxyStatus.listening &&
                                  state.ownerAddress != null &&
                                  state.proxyHttpPort != null) ...[
                                const SizedBox(height: 12),
                                _LaptopSetupCard(
                                  state: state,
                                  // The counters are not on the stream, they come on the heartbeat.
                                  flowing: (_usage?.activeConnections ?? 0) > 0,
                                ),
                              ],
                              if (_usage?.batteryWarning
                                  case final warning?) ...[
                                const SizedBox(height: 12),
                                _BatteryWarnChip(
                                  message: warning,
                                  onOpen: _openPower,
                                ),
                              ],
                              if (!_setup.batteryExempt) ...[
                                const SizedBox(height: 12),
                                _BatteryChip(
                                  onOpen: () async {
                                    await showBatterySheet(
                                      context,
                                      _bridge,
                                      _setup,
                                    );
                                    await _loadSetup();
                                  },
                                ),
                              ],
                              const SizedBox(height: 12),
                              _UsageRow(usage: _usage, onReset: _resetUsage),
                            ],
                          ),
                        ),
                      ),
                    ),
                  ),
                  const SizedBox(height: 16),
                  _PrimaryAction(state: state, onStart: _start, onStop: _stop),
                ],
              ),
            );
          },
        ),
      ),
    );
  }
}

/// The `getState` heartbeat. Two seconds: the counter looks smooth but bridge calls stay sparse
/// (§7, "sparse UI updates").
const Duration _pollInterval = Duration(seconds: 2);

/// Current speed through the tunnel, under the status.
class _SpeedRow extends StatelessWidget {
  const _SpeedRow({required this.rate});

  final Rate rate;

  @override
  Widget build(BuildContext context) {
    final style = Theme.of(context).textTheme.titleMedium;
    return Row(
      mainAxisAlignment: MainAxisAlignment.center,
      children: [
        Text('↓ ${formatRate(rate.down)}', style: style),
        const SizedBox(width: 24),
        Text('↑ ${formatRate(rate.up)}', style: style),
      ],
    );
  }
}

/// The screen's at-a-glance answer: **is it working, and if not, why.**
///
/// In the old screen this information was spread over three separate cards
/// (`_StatusBadge`, `_ProxyCard`, `_ErrorCard`) and all three could be visible at the same
/// time. Here there is a single surface: a large status ring, a one-sentence reason, and a
/// fix button if there is one.
class _StatusHero extends StatefulWidget {
  const _StatusHero({
    required this.state,
    required this.cellularSettled,
    required this.bridge,
  });

  final EngineState state;
  final bool cellularSettled;
  final NativeBridge bridge;

  @override
  State<_StatusHero> createState() => _StatusHeroState();
}

class _StatusHeroState extends State<_StatusHero>
    with SingleTickerProviderStateMixin {
  /// The outer ring's "breathing" — it moves only while the tunnel is ready or being set up; when
  /// stopped it is still (§7: an idle UI is idle).
  late final AnimationController _breath = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 2400),
  );

  EngineState get state => widget.state;
  bool get cellularSettled => widget.cellularSettled;
  NativeBridge get bridge => widget.bridge;

  @override
  void dispose() {
    _breath.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;
    final colors = context.appColors;
    final ready = state.isTunnelReady;
    final pulsing =
        state.status == EngineStatus.starting ||
        (state.status == EngineStatus.active && ready);
    if (pulsing && !_breath.isAnimating) {
      _breath.repeat(reverse: true);
    } else if (!pulsing && _breath.isAnimating) {
      _breath.stop();
    }

    final (label, color, icon) = switch (state.status) {
      EngineStatus.idle => (
        'Stopped',
        scheme.outline,
        Icons.power_settings_new_rounded,
      ),
      EngineStatus.starting => (
        'Starting…',
        colors.warning,
        Icons.wifi_tethering,
      ),
      EngineStatus.active when ready => (
        'Tunnel ready',
        colors.success,
        Icons.lock_outline_rounded,
      ),
      EngineStatus.active => (
        'Tunnel not ready',
        scheme.error,
        Icons.error_outline_rounded,
      ),
      EngineStatus.failed => (
        'Error',
        scheme.error,
        Icons.error_outline_rounded,
      ),
    };

    final remedy = _remedy;

    return Column(
      children: [
        const SizedBox(height: 12),
        AnimatedBuilder(
          animation: _breath,
          builder: (context, _) {
            final t = pulsing ? Curves.easeInOut.transform(_breath.value) : 0.0;
            return SizedBox(
              width: 150,
              height: 150,
              child: Stack(
                alignment: Alignment.center,
                children: [
                  Container(
                    width: 120 + 30 * t,
                    height: 120 + 30 * t,
                    decoration: BoxDecoration(
                      shape: BoxShape.circle,
                      color: color.withValues(alpha: 0.07 * (1 - t * 0.5)),
                    ),
                  ),
                  Container(
                    width: 100,
                    height: 100,
                    decoration: BoxDecoration(
                      shape: BoxShape.circle,
                      color: color.withValues(alpha: 0.14),
                    ),
                    child: Icon(icon, size: 40, color: color),
                  ),
                ],
              ),
            );
          },
        ),
        const SizedBox(height: 12),
        AnimatedSwitcher(
          duration: const Duration(milliseconds: 220),
          child: Text(
            label,
            key: ValueKey(label),
            textAlign: TextAlign.center,
            style: theme.textTheme.headlineMedium?.copyWith(color: color),
          ),
        ),
        const SizedBox(height: 6),
        Text(
          _detail,
          textAlign: TextAlign.center,
          style: theme.textTheme.bodyMedium?.copyWith(
            color: scheme.onSurfaceVariant,
          ),
        ),
        if (remedy != null) ...[
          const SizedBox(height: 12),
          OutlinedButton(
            onPressed: remedy.onPressed,
            child: Text(remedy.label),
          ),
        ],
      ],
    );
  }

  /// One-sentence reason. The order is the diagnostic order: with no group the proxy's state
  /// is irrelevant, with no listener the cellular state is irrelevant.
  String get _detail {
    switch (state.status) {
      case EngineStatus.idle:
        // If it closed by itself, **why** it closed is shown here. The label is still
        // "Stopped" (gray): idle shutdown and the battery threshold are enforced policies, not errors.
        return state.closeReason ?? 'The hotspot is off.';
      case EngineStatus.starting:
        return 'Forming the group, this may take a few seconds.';
      case EngineStatus.failed:
        return state.errorMessage ?? 'Unknown error.';
      case EngineStatus.active:
        if (state.isTunnelReady) {
          // The larger of the two views: the P2P layer sees a device that joined the network
          // but is not set up yet, the proxy sees one the P2P layer does not list.
          final count = state.connectedDeviceCount > state.clientCount
              ? state.connectedDeviceCount
              : state.clientCount;
          return switch (count) {
            0 => 'Ready — waiting for a device',
            1 => '1 device connected',
            _ => '$count devices connected',
          };
        }
        return _fault;
    }
  }

  String get _fault {
    if (state.proxyStatus == ProxyStatus.failed) {
      return 'Could not open the listener: ${state.proxyErrorMessage ?? "unknown error"}';
    }
    if (state.proxyStatus != ProxyStatus.listening) {
      return 'The listener is not open yet.';
    }
    if (!state.cellularReady) {
      // This line is what cellularInterface is really for: it turns "the internet doesn't work"
      // into something readable on screen without an adb cable (§4.4).
      final iface = state.cellularInterface;
      final base =
          'No cellular network — outbound connections cannot be opened.'
          '${iface == null ? "" : " Interface: $iface."}';
      // Telling "data off" from "no signal" cannot be read reliably without an extra
      // permission: that is why the sentence says "may".
      return cellularSettled ? '$base Cellular data may be off.' : base;
    }
    return 'The group is not up.';
  }

  /// Which error opens which screen. The button is chosen from `errorCode`, not from the
  /// message text: the text changes, the code does not. `unsupported` and `channelLost`
  /// deliberately have no button — the first has no fix, the second's fix is already Start.
  _Remedy? get _remedy {
    if (state.status == EngineStatus.failed) {
      return switch (state.errorCode) {
        EngineErrorCode.wifiOff => _Remedy(
          "Turn Wi-Fi on",
          bridge.openWifiPanel,
        ),
        EngineErrorCode.busy => _Remedy(
          'Open Wi-Fi settings',
          bridge.openWifiPanel,
        ),
        EngineErrorCode.permission => _Remedy(
          'Open settings',
          bridge.openAppSettings,
        ),
        EngineErrorCode.unsupported ||
        EngineErrorCode.channelLost ||
        EngineErrorCode.unknown => null,
      };
    }
    // Without cellular the fix is the internet panel — the data switch and signal are visible there.
    final cellularFault =
        state.isActive &&
        state.proxyStatus == ProxyStatus.listening &&
        !state.cellularReady;
    if (cellularFault && cellularSettled) {
      return _Remedy('Open internet settings', bridge.openInternetPanel);
    }
    return null;
  }
}

/// The fix button of an error.
class _Remedy {
  const _Remedy(this.label, this.onPressed);

  final String label;
  final VoidCallback onPressed;
}

/// Everything needed to connect the laptop — **a single card.**
///
/// It used to be split in two (`_Credentials` carried the network info, `_ProxyCard` the
/// proxy addresses) but for the user they are the same job: "what do I type on the laptop".
class _ConnectionCard extends StatelessWidget {
  const _ConnectionCard({required this.state});

  final EngineState state;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Card(
      margin: EdgeInsets.zero,
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            if (state.ssid != null)
              _CopyRow(label: 'Network name', value: state.ssid!),
            if (state.passphrase != null) ...[
              const Divider(height: 24),
              _CopyRow(label: 'Password', value: state.passphrase!, mono: true),
            ],
            // If the HTTP port is up, the laptop steps are on a separate card ([_LaptopSetupCard]).
            // Only the half-working case remains here: SOCKS5 is there, HTTP (and PAC) is not.
            if (state.proxyStatus == ProxyStatus.listening &&
                state.ownerAddress != null &&
                state.proxyHttpPort == null) ...[
              const Divider(height: 24),
              ...[
                _CopyRow(
                  label: 'SOCKS5 proxy',
                  value: '${state.ownerAddress}:${state.proxyPort}',
                  mono: true,
                ),
                const SizedBox(height: 8),
                // We do not hide the half-working state: SOCKS5 is up but the HTTP port (and
                // the setup page with it) is not.
                Text(
                  'The HTTP port could not be opened — another app may be holding it. '
                  'SOCKS5 keeps working.',
                  style: theme.textTheme.bodySmall?.copyWith(
                    color: theme.colorScheme.error,
                  ),
                ),
              ],
            ],
            if (state.hasCredentials) ...[
              const SizedBox(height: 8),
              TextButton.icon(
                onPressed: () => showWifiQrSheet(
                  context,
                  ssid: state.ssid!,
                  passphrase: state.passphrase!,
                  proxy:
                      state.ownerAddress != null && state.proxyHttpPort != null
                      ? 'http://${state.ownerAddress}:${state.proxyHttpPort}'
                      : null,
                ),
                icon: const Icon(Icons.qr_code_rounded),
                label: const Text('Show QR code'),
              ),
            ],
            if (state.band != null) ...[
              const SizedBox(height: 12),
              Text('Band: ${state.band}', style: theme.textTheme.bodySmall),
            ],
          ],
        ),
      ),
    );
  }
}

/// What to do on the laptop — **inside the app**, without sending the user to a website.
///
/// An earlier version said "open this address in a browser" and left the steps to a page
/// served by the phone, so the user had to know a page's address. Now the steps are here
/// and the only thing to type is `http://IP:PORT` — the root serves the PAC to a
/// non-browser request (`SetupPages.respond`).
///
/// Once the laptop starts going through the proxy (`activeConnections` > 0 on the heartbeat)
/// it collapses to a single line: setup is done once and should not take up space afterwards.
class _LaptopSetupCard extends StatefulWidget {
  const _LaptopSetupCard({required this.state, required this.flowing});

  final EngineState state;

  /// Is the laptop going through the proxy — from the [_HotspotScreenState._usage] heartbeat.
  final bool flowing;

  @override
  State<_LaptopSetupCard> createState() => _LaptopSetupCardState();
}

enum _Os {
  mac('Mac', Icons.laptop_mac_rounded),
  windows('Windows', Icons.window_rounded),
  ios('iOS', Icons.phone_iphone_rounded),
  android('Android', Icons.android_rounded),
  linux('Linux', Icons.terminal_rounded);

  const _Os(this.label, this.icon);

  final String label;
  final IconData icon;
}

class _OsTile extends StatelessWidget {
  const _OsTile({
    required this.os,
    required this.selected,
    required this.onTap,
  });

  final _Os os;
  final bool selected;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final fg = selected ? scheme.primary : scheme.onSurfaceVariant;
    return Semantics(
      button: true,
      selected: selected,
      label: os.label,
      excludeSemantics: true,
      child: Material(
        color: selected
            ? scheme.primary.withValues(alpha: 0.12)
            : Colors.transparent,
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(16),
          side: BorderSide(
            color: selected ? scheme.primary : scheme.outlineVariant,
            width: selected ? 1.5 : 1,
          ),
        ),
        clipBehavior: Clip.antiAlias,
        child: InkWell(
          onTap: onTap,
          child: SizedBox(
            height: 68,
            child: Column(
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                Icon(os.icon, size: 22, color: fg),
                const SizedBox(height: 6),
                Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 2),
                  child: FittedBox(
                    fit: BoxFit.scaleDown,
                    child: Text(
                      os.label,
                      maxLines: 1,
                      style: Theme.of(context).textTheme.labelMedium?.copyWith(
                        color: fg,
                        fontWeight: selected
                            ? FontWeight.w600
                            : FontWeight.w500,
                      ),
                    ),
                  ),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}

class _LaptopSetupCardState extends State<_LaptopSetupCard> {
  _Os _os = _Os.mac;
  bool _expanded = false;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final state = widget.state;
    final address = 'http://${state.ownerAddress}:${state.proxyHttpPort}';
    final flowing = widget.flowing;

    if (flowing && !_expanded) {
      return Card(
        margin: EdgeInsets.zero,
        child: ListTile(
          leading: Icon(
            Icons.check_circle_rounded,
            color: context.appColors.success,
          ),
          title: const Text('Sharing your mobile data'),
          trailing: TextButton(
            onPressed: () => setState(() => _expanded = true),
            child: const Text('Add a device'),
          ),
        ),
      );
    }

    final steps = switch (_os) {
      _Os.mac => const [
        'System Settings › Wi-Fi › Details next to this network',
        "Proxies › turn on Automatic proxy configuration",
        'Type the address below into the URL box, then OK',
      ],
      _Os.windows => const [
        'Settings › Network & Internet › Proxy',
        'Use setup script › Set up',
        'Type the address below into the script address, then Save',
      ],
      _Os.ios => const [
        'Settings › Wi-Fi › ⓘ next to this network',
        'Configure Proxy › Automatic',
        'Type the address below into the URL box, then Save',
      ],
      _Os.android => const [
        'Settings › Wi-Fi › this network › Edit (or ⚙)',
        'Advanced › Proxy › Proxy Auto-Config',
        'Type the address below into the PAC URL, then Save',
      ],
      _Os.linux => const [
        'Settings › Network › Network Proxy',
        'Choose Automatic',
        'Type the address below into the Configuration URL',
      ],
    };

    return Card(
      margin: EdgeInsets.zero,
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text('Set up a device', style: theme.textTheme.titleMedium),
            const SizedBox(height: 2),
            Text(
              state.connectedDeviceCount > 0
                  ? 'Done once. You do not have to turn it off when you return to your home network.'
                  : 'Join the network above, then set the proxy once.',
              style: theme.textTheme.bodySmall,
            ),
            const SizedBox(height: 12),
            // Five equal tiles in one row: icon over a short name. Equal widths keep it
            // symmetric, and the names are short enough to fit a phone without wrapping.
            Row(
              children: [
                for (final (i, os) in _Os.values.indexed) ...[
                  if (i > 0) const SizedBox(width: 6),
                  Expanded(
                    child: _OsTile(
                      os: os,
                      selected: _os == os,
                      onTap: () => setState(() => _os = os),
                    ),
                  ),
                ],
              ],
            ),
            const SizedBox(height: 12),
            for (final (i, step) in steps.indexed)
              Padding(
                padding: const EdgeInsets.only(bottom: 6),
                child: Row(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    SizedBox(
                      width: 22,
                      child: Text(
                        '${i + 1}.',
                        style: theme.textTheme.bodyMedium?.copyWith(
                          fontWeight: FontWeight.w600,
                        ),
                      ),
                    ),
                    Expanded(
                      child: Text(step, style: theme.textTheme.bodyMedium),
                    ),
                  ],
                ),
              ),
            const SizedBox(height: 6),
            Text('Easy setup address', style: theme.textTheme.labelMedium),
            const SizedBox(height: 6),
            Container(
              width: double.infinity,
              padding: const EdgeInsets.symmetric(vertical: 12, horizontal: 14),
              decoration: BoxDecoration(
                color: context.appColors.surface2,
                borderRadius: BorderRadius.circular(14),
              ),
              // A split address gets typed wrongly: one line, shrinking if needed.
              child: FittedBox(
                fit: BoxFit.scaleDown,
                child: Text(
                  address,
                  maxLines: 1,
                  style: theme.textTheme.titleLarge?.copyWith(
                    fontFamily: AppTheme.mono,
                    fontWeight: FontWeight.w600,
                  ),
                ),
              ),
            ),
            const SizedBox(height: 10),
            const SizedBox(height: 4),
            Theme(
              data: theme.copyWith(dividerColor: Colors.transparent),
              child: ExpansionTile(
                tilePadding: EdgeInsets.zero,
                childrenPadding: const EdgeInsets.only(bottom: 4),
                title: Text('Manual setup', style: theme.textTheme.titleSmall),
                subtitle: Text(
                  'If the automatic address does not work or your app does not '
                  'read the system setting',
                  style: theme.textTheme.bodySmall,
                ),
                children: [
                  _CopyRow(
                    label: 'HTTP proxy',
                    value: '${state.ownerAddress}:${state.proxyHttpPort}',
                    mono: true,
                  ),
                  const Divider(height: 20),
                  _CopyRow(
                    label: 'SOCKS5 proxy',
                    value: '${state.ownerAddress}:${state.proxyPort}',
                    mono: true,
                  ),
                ],
              ),
            ),
            if (flowing)
              Align(
                alignment: Alignment.centerRight,
                child: TextButton(
                  onPressed: () => setState(() => _expanded = false),
                  child: const Text('Hide'),
                ),
              ),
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
              content: Text('$label copied'),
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
                    fontFamily: mono ? AppTheme.mono : null,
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

/// The reminder that stays until the exemption is granted — the row that replaces the setup page.
///
/// §7 defense layer 2 describes the exemption as "not an optional setting"; the bottom
/// sheet asks once, and this row stays visible afterwards. A proxy killed for lacking the
/// exemption is exactly §7's silent failure.
class _BatteryChip extends StatelessWidget {
  const _BatteryChip({required this.onOpen});

  final VoidCallback onOpen;

  @override
  Widget build(BuildContext context) => _NoticeRow(
    icon: Icons.battery_saver_outlined,
    message:
        'The phone may put the tunnel to sleep — battery permission not granted',
    onOpen: onOpen,
  );
}

/// Battery is low — the row that leads to the settings sheet.
///
/// **The text comes from the native side** (`BatteryPolicy.note`): that is the side that knows
/// the threshold and the "charging but battery still dropping" rule. Comparing against a
/// threshold here would keep a copy of the rule in two places. Both can be visible at the
/// same time: one says "the phone may put the tunnel to sleep", the other "the tunnel will shut itself down".
class _BatteryWarnChip extends StatelessWidget {
  const _BatteryWarnChip({required this.message, required this.onOpen});

  final String message;
  final VoidCallback onOpen;

  @override
  Widget build(BuildContext context) => _NoticeRow(
    icon: Icons.battery_alert_outlined,
    message: message,
    onOpen: onOpen,
  );
}

/// Shared warning row: amber-toned, borderless, tappable.
class _NoticeRow extends StatelessWidget {
  const _NoticeRow({
    required this.icon,
    required this.message,
    required this.onOpen,
  });

  final IconData icon;
  final String message;
  final VoidCallback onOpen;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final warn = context.appColors.warning;
    return Material(
      color: warn.withValues(alpha: 0.12),
      borderRadius: BorderRadius.circular(16),
      clipBehavior: Clip.antiAlias,
      child: InkWell(
        onTap: onOpen,
        child: Padding(
          padding: const EdgeInsets.fromLTRB(16, 12, 12, 12),
          child: Row(
            children: [
              Icon(icon, size: 20, color: warn),
              const SizedBox(width: 12),
              Expanded(child: Text(message, style: theme.textTheme.bodyMedium)),
              Icon(
                Icons.chevron_right,
                color: theme.colorScheme.onSurfaceVariant,
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// Data carried — **a single row.**
///
/// **Why two numbers.** The session value is for diagnostics ("did that download really go
/// through the proxy"), the persistent total is for the project's real question ("how much
/// did I burn on this plan"). Values come from `getState`, not from the stream (§7).
class _UsageRow extends StatelessWidget {
  const _UsageRow({required this.usage, required this.onReset});

  final EngineState? usage;
  final VoidCallback onReset;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final state = usage;
    Widget stat(String label, String value) => Expanded(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(label, style: theme.textTheme.labelMedium),
          const SizedBox(height: 2),
          Text(value, style: theme.textTheme.titleMedium),
        ],
      ),
    );
    return Padding(
      padding: const EdgeInsets.only(left: 4),
      child: Row(
        children: [
          stat(
            'This session',
            state == null ? '—' : formatBytes(state.sessionBytes),
          ),
          stat('Total', state == null ? '—' : formatBytes(state.totalBytes)),
          IconButton(
            onPressed: onReset,
            icon: const Icon(Icons.restart_alt_rounded, size: 20),
            color: theme.colorScheme.onSurfaceVariant,
            tooltip: 'Reset the total counter',
          ),
        ],
      ),
    );
  }
}

/// The screen's only primary action, fixed at the bottom.
class _PrimaryAction extends StatelessWidget {
  const _PrimaryAction({
    required this.state,
    required this.onStart,
    required this.onStop,
  });

  final EngineState state;
  final VoidCallback onStart;
  final VoidCallback onStop;

  @override
  Widget build(BuildContext context) {
    const size = Size.fromHeight(56);
    // When active the emphasis is on the status indicator; Stop stays neutral and outlined.
    if (state.isActive) {
      return OutlinedButton.icon(
        onPressed: onStop,
        style: OutlinedButton.styleFrom(minimumSize: size),
        icon: const Icon(Icons.stop_rounded),
        label: const Text('Stop'),
      );
    }
    return FilledButton.icon(
      onPressed: state.isBusy ? null : onStart,
      style: FilledButton.styleFrom(minimumSize: size),
      icon: const Icon(Icons.play_arrow_rounded),
      label: Text(state.isBusy ? 'Starting…' : 'Start'),
    );
  }
}
