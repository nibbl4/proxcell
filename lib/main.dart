import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'core/bridge/native_bridge.dart';
import 'features/intro/intro_overlay.dart';
import 'features/shell/home_shell.dart';
import 'shared/theme/app_theme.dart';

void main() => runApp(const ProxcellApp());

class ProxcellApp extends StatefulWidget {
  const ProxcellApp({super.key});

  @override
  State<ProxcellApp> createState() => _ProxcellAppState();
}

class _ProxcellAppState extends State<ProxcellApp> {
  final NativeBridge _bridge = NativeBridge();
  final ValueNotifier<ThemeMode> _mode = ValueNotifier(ThemeMode.system);

  /// The intro plays once per process start, on top of the already-running control screen.
  bool _showIntro = true;

  @override
  void initState() {
    super.initState();
    _bridge.themeMode().then((m) {
      if (mounted) _mode.value = m;
    }, onError: (_) {});
  }

  @override
  void dispose() {
    _mode.dispose();
    super.dispose();
  }

  Future<void> _setMode(ThemeMode mode) async {
    _mode.value = mode;
    try {
      await _bridge.setThemeMode(mode);
    } on PlatformException {
      // Even if saving fails, the choice stays in effect for this session.
    }
  }

  @override
  Widget build(BuildContext context) => ValueListenableBuilder<ThemeMode>(
    valueListenable: _mode,
    builder: (context, mode, _) => MaterialApp(
      title: 'Proxcell',
      debugShowCheckedModeBanner: false,
      theme: AppTheme.light(),
      darkTheme: AppTheme.dark(),
      themeMode: mode,
      builder: (context, child) {
        final dark = Theme.of(context).brightness == Brightness.dark;
        return AnnotatedRegion<SystemUiOverlayStyle>(
          value: SystemUiOverlayStyle(
            statusBarColor: Colors.transparent,
            systemNavigationBarColor: Colors.transparent,
            statusBarIconBrightness: dark ? Brightness.light : Brightness.dark,
            systemNavigationBarIconBrightness: dark
                ? Brightness.light
                : Brightness.dark,
          ),
          child: child!,
        );
      },
      // No gate: the control screen is already running underneath the intro.
      home: Stack(
        children: [
          HomeShell(themeMode: mode, onThemeMode: _setMode),
          if (_showIntro)
            Positioned.fill(
              child: IntroOverlay(
                onFinished: () => setState(() => _showIntro = false),
              ),
            ),
        ],
      ),
    ),
  );
}
