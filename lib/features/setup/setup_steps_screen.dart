import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../core/bridge/native_bridge.dart';
import '../../core/models/setup_status.dart';

/// §7 savunma katmanı 2: kurulum adımı olarak sunulan iki sistem ayarı.
///
/// **Neden bloklayan bir kapı değil.** `PermissionGate`'in bloklaması doğru, çünkü
/// `NEARBY_WIFI_DEVICES` olmadan grup *hiç* kurulamıyor. Muafiyet öyle değil: proxy
/// muafiyet alınmadan da çalışıyor, yalnız sistem tarafından öldürülmeye açık kalıyor.
/// Üstelik ikinci adım (Samsung uygulama uykusu) **okunamıyor** — kapı "yaptım" onayına
/// güvenmek zorunda kalır, yani kullanıcı hiçbir şey yapmadan geçebilirdi. Kapı olmayan
/// bir kapı tiyatrodur; onun yerine ekran atlanabiliyor ve muafiyet alınana kadar
/// hotspot ekranındaki kart durmaya devam ediyor.
class SetupStepsScreen extends StatefulWidget {
  const SetupStepsScreen({required this.onDone, this.bridge, super.key});

  /// "Devam et" / "Şimdilik geç"in sonrası: kapıda ilerlemek, karttan gelindiyse geri dönmek.
  final VoidCallback onDone;

  final NativeBridge? bridge;

  @override
  State<SetupStepsScreen> createState() => _SetupStepsScreenState();
}

class _SetupStepsScreenState extends State<SetupStepsScreen>
    with WidgetsBindingObserver {
  late final NativeBridge _bridge = widget.bridge ?? NativeBridge();

  SetupStatus _status = SetupStatus.unknown;
  bool _loaded = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _load();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  /// Adımlar **sistem ekranlarında** yapılıyor, bu ekranda değil: tek güncellenme anı
  /// kullanıcının geri dönmesi. `PermissionGate` de aynı yolu kullanıyor.
  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _load();
  }

  Future<void> _load() async {
    try {
      final status = await _bridge.setupStatus();
      if (mounted) {
        setState(() {
          _status = status;
          _loaded = true;
        });
      }
    } on PlatformException {
      // Köprü henüz bağlanmadıysa sessiz geç: bir sonraki dönüşte okunur.
      if (mounted) setState(() => _loaded = true);
    }
  }

  Future<void> _openExemption() async {
    try {
      await _bridge.openBatteryExemption();
    } on PlatformException catch (e) {
      _say('Muafiyet ekranı açılamadı: ${e.message}');
    }
  }

  Future<void> _openSleepSettings() async {
    try {
      final samsungScreen = await _bridge.openAppSleepSettings();
      if (!samsungScreen) {
        // Hangi ekrana düşüldüğü söylenmezse kullanıcı "yanlış ekran açıldı" sanıyor.
        _say(
          'Samsung bakım ekranı bulunamadı — açılan uygulama ayarlarında '
          'Pil bölümüne gir.',
        );
      }
    } on PlatformException catch (e) {
      _say('Ayarlar açılamadı: ${e.message}');
    }
  }

  Future<void> _markSleep(bool done) async {
    try {
      final status = await _bridge.markSleepStepDone(done);
      if (mounted) setState(() => _status = status);
    } on PlatformException catch (e) {
      _say('Kaydedilemedi: ${e.message}');
    }
  }

  Future<void> _finish() async {
    try {
      await _bridge.markSetupSeen();
    } on PlatformException {
      // Kaydedilemese bile kullanıcıyı ekranda tutmak doğru değil; kart zaten duruyor.
    }
    widget.onDone();
  }

  void _say(String message) {
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(message)));
  }

  @override
  Widget build(BuildContext context) {
    if (!_loaded) {
      return const Scaffold(body: Center(child: CircularProgressIndicator()));
    }
    final theme = Theme.of(context);
    return Scaffold(
      appBar: AppBar(title: const Text('Kurulum')),
      body: SafeArea(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(20, 8, 20, 20),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Expanded(
                child: SingleChildScrollView(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      Text(
                        'Telefon, uzun süre ekranda olmayan uygulamaları uyutuyor. '
                        'Proxcell uyutulursa dizüstü internetini kaybeder ve bunu '
                        'anında fark etmezsin.',
                        style: theme.textTheme.bodyMedium,
                      ),
                      const SizedBox(height: 20),
                      _StepCard(
                        index: 1,
                        title: 'Pil optimizasyonundan muaf tut',
                        body: _status.batteryExempt
                            ? 'Muafiyet verildi. Sistem bu uygulamayı pil '
                                  'optimizasyonuna almıyor.'
                            : 'Açılan diyalogda "İzin ver" demen yeterli.',
                        done: _status.batteryExempt,
                        verified: true,
                        action: _status.batteryExempt ? null : 'İzin ver',
                        onAction: _openExemption,
                      ),
                      const SizedBox(height: 12),
                      _StepCard(
                        index: 2,
                        title: 'Uygulamayı uyutma listesinden çıkar',
                        body: _status.sleepScreenAvailable
                            ? 'Açılan sayfada Proxcell "Uyuyan uygulamalar" ve '
                                  '"Derin uykudaki uygulamalar" listelerinde '
                                  'olmamalı; "Hiç uyutulmayacak uygulamalar" '
                                  'listesine eklemek en sağlamı.'
                            : 'Bu cihazda Samsung bakım ekranı yok. Uygulama '
                                  'ayarlarında Pil bölümünü "Kısıtlanmamış" yap.',
                        done: _status.sleepStepDone,
                        verified: false,
                        action: 'Ayarları aç',
                        onAction: _openSleepSettings,
                        footer: CheckboxListTile(
                          contentPadding: EdgeInsets.zero,
                          controlAffinity: ListTileControlAffinity.leading,
                          dense: true,
                          value: _status.sleepStepDone,
                          onChanged: (value) => _markSleep(value ?? false),
                          title: const Text('Bu adımı yaptım'),
                          subtitle: const Text(
                            'Bu adım sistemden okunamıyor — işaret yalnız senin notun.',
                          ),
                        ),
                      ),
                      const SizedBox(height: 12),
                      Text(
                        'Adaptif pil yeni uygulamaları birkaç gün "nadir" sayar; '
                        'bu kendiliğinden gevşiyor.',
                        style: theme.textTheme.bodySmall,
                      ),
                    ],
                  ),
                ),
              ),
              const SizedBox(height: 12),
              FilledButton(
                onPressed: _finish,
                child: Text(_status.complete ? 'Devam et' : 'Şimdilik geç'),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// Tek adım. [verified] doğrulanabilirliği anlatıyor, [done] yapılıp yapılmadığını:
/// doğrulanamayan adımın tiki başka türlü çiziliyor ki ikisi karışmasın.
class _StepCard extends StatelessWidget {
  const _StepCard({
    required this.index,
    required this.title,
    required this.body,
    required this.done,
    required this.verified,
    required this.onAction,
    this.action,
    this.footer,
  });

  final int index;
  final String title;
  final String body;
  final bool done;
  final bool verified;
  final String? action;
  final VoidCallback onAction;
  final Widget? footer;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final color = done
        ? (verified ? Colors.green.shade700 : theme.colorScheme.primary)
        : theme.colorScheme.outline;
    return Card(
      margin: EdgeInsets.zero,
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Row(
              children: [
                Icon(
                  done
                      ? (verified ? Icons.check_circle : Icons.check_circle_outline)
                      : Icons.radio_button_unchecked,
                  color: color,
                ),
                const SizedBox(width: 10),
                Expanded(
                  child: Text(
                    '$index. $title',
                    style: theme.textTheme.titleMedium,
                  ),
                ),
              ],
            ),
            const SizedBox(height: 8),
            Text(body, style: theme.textTheme.bodyMedium),
            ?footer,
            if (action != null) ...[
              const SizedBox(height: 8),
              Align(
                alignment: Alignment.centerLeft,
                child: OutlinedButton(onPressed: onAction, child: Text(action!)),
              ),
            ],
          ],
        ),
      ),
    );
  }
}

/// İlk açılışta kurulum ekranını bir kez öne çıkaran kapı.
///
/// Ölçüt **[SetupStatus.setupSeen]**, adımların tamamlanması değil: "Şimdilik geç"
/// diyen kullanıcıyı her açılışta aynı ekrana düşürmek, adımı ayar değil engel yapardı.
/// Yapılmamış adım kaybolmuyor — hotspot ekranındaki kart duruyor.
class SetupGate extends StatefulWidget {
  const SetupGate({required this.child, super.key});

  final Widget child;

  @override
  State<SetupGate> createState() => _SetupGateState();
}

class _SetupGateState extends State<SetupGate> {
  final NativeBridge _bridge = NativeBridge();

  bool? _showSetup;

  @override
  void initState() {
    super.initState();
    _decide();
  }

  Future<void> _decide() async {
    bool show = false;
    try {
      final status = await _bridge.setupStatus();
      show = !status.setupSeen && !status.complete;
    } on PlatformException {
      // Köprü cevap vermediyse yol açılır: kurulum ekranı uygulamanın önüne geçmemeli.
    }
    if (mounted) setState(() => _showSetup = show);
  }

  @override
  Widget build(BuildContext context) => switch (_showSetup) {
    null => const Scaffold(body: Center(child: CircularProgressIndicator())),
    true => SetupStepsScreen(
      bridge: _bridge,
      onDone: () => setState(() => _showSetup = false),
    ),
    false => widget.child,
  };
}
