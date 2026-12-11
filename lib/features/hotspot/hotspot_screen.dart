import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../core/bridge/native_bridge.dart';
import '../../core/models/engine_state.dart';
import '../../core/models/group_settings.dart';
import '../../core/models/power_settings.dart';
import '../../core/models/setup_status.dart';
import '../../shared/format.dart';
import '../../shared/theme/app_colors.dart';
import '../../shared/theme/app_theme.dart';
import '../power/power_settings_sheet.dart';
import '../setup/battery_sheet.dart';
import '../setup/permission_prompt.dart';
import 'group_settings_sheet.dart';

/// Uygulamanın **tek** ekranı: durum, başlat/durdur, bağlantı bilgileri, veri sayacı.
///
/// **09.10'da yeniden kuruldu.** Önceki hali kullanıcıyı iki kapıyla karşılıyordu (izin
/// ekranı, kurulum sayfası) ve asıl ekran da yukarıdan aşağı sıralanmış kartlardan
/// ibaretti — kullanıcının değerlendirmesi: *"açılış sayfası rezalet, indirdiğim vpnler
/// daha modern ve kolay."* Yeni düzen o geri bildirimin karşılığı:
///
/// - **Kapı yok.** Uygulama doğrudan buraya açılıyor; izin Başlat'a basınca isteniyor,
///   pil muafiyeti ilk başarılı başlatmadan sonra alt sayfayla soruluyor.
/// - **Tek bakışta cevap.** Ekranın üstü büyük bir durum göstergesi ve altında tek bir
///   birincil düğme; ayrıntı kartları ancak anlamlı olduklarında beliriyor.
/// - **Teşhis kaybolmadı.** Tünel hazır değilken *hangi* koşulun düştüğü ve varsa
///   çözüm düğmesi aynı yerde duruyor (§7: sessiz başarısızlığı önlemek).
///
/// **İki veri yolu var ve karıştırılmamalı (§3, §7).** Durum akışı olay güdümlü ve
/// nadir. Bayt sayaçları akışta **yok** — bir sayfa yüklemede binlerce kez değişiyorlar;
/// onlar [_pollUsage] ile ve yalnız ekran öndeyken çekiliyor.
class HotspotScreen extends StatefulWidget {
  const HotspotScreen({
    super.key,
    this.themeMode = ThemeMode.system,
    this.onThemeMode,
  });

  /// Tema seçicinin şu anki değeri ve değişince çağrılacak geri çağrı (`main.dart` sahibi).
  final ThemeMode themeMode;
  final ValueChanged<ThemeMode>? onThemeMode;

  @override
  State<HotspotScreen> createState() => _HotspotScreenState();
}

class _HotspotScreenState extends State<HotspotScreen>
    with WidgetsBindingObserver {
  final NativeBridge _bridge = NativeBridge();

  Timer? _poll;

  /// `getState`ten gelen son durum — **yalnız sayaçlar için**. Akıştan gelen durumda
  /// bayt alanları 0 olduğu için ekran onları buradan okuyor; ikisini karıştırmak
  /// sayacın her olayda sıfıra düşüp titremesi demekti.
  EngineState? _usage;

  SetupStatus _setup = SetupStatus.unknown;

  /// Güç ayarlarının son okunan hali — ayar sayfasının başlangıç değerleri ve
  /// `GroupSettingsSheet`'in dibindeki özet satırı için.
  ///
  /// Nabızdan **gelmiyor**: ayar yalnız kullanıcı değiştirdiğinde değişiyor, saniyede
  /// bir çekmek §7'nin "seyrek arayüz güncellemesi" maddesinin karşılığı olmaz.
  PowerSettings _power = PowerSettings.fallback;

  /// Grup ne zamandan beri aktif — **yalnız hücresel ipucunun bekleme penceresi için.**
  ///
  /// `CellularBinder.start()` bir `requestNetwork` dosyalıyor ve hücresel ağ saniyeler
  /// sonra gelebiliyor. O pencerede `cellularReady` zaten `false`, yani "hücresel veri
  /// kapalı olabilir" ipucunu hemen göstermek yanlış alarm olurdu.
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

  /// Ekran arkaya düşünce nabız duruyor: §7'nin pil disiplini, ve arka planda zaten
  /// kimse okumuyor. Kalıcı toplamın sahibi native taraf olduğu için bu sırada veri
  /// kaybı yok — sayaç orada işliyor.
  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _pollUsage();
      // Muafiyet sistem ekranında veriliyor: kullanıcı oradan dönerken kart düşmeli.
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
      setState(() {
        _usage = state;
        // Pencere burada tutuluyor, `build` içinde değil: `build`'de zaman okumak
        // çizime yan etki sokmak olurdu.
        if (state.isActive) {
          _activeSince ??= DateTime.now();
        } else {
          _activeSince = null;
        }
      });
      // Tünel ilk kez gerçekten ayağa kalktıysa muafiyeti **şimdi** sor: kullanıcı
      // neyi koruduğunu görmüş oluyor.
      if (state.isActive) await _maybeAskBattery();
    } on PlatformException {
      // Motor henüz bağlanmadıysa sessiz geç: bir sonraki tik tekrar deneyecek.
    }
  }

  Future<void> _loadSetup() async {
    try {
      final setup = await _bridge.setupStatus();
      if (mounted) setState(() => _setup = setup);
    } on PlatformException {
      // Köprü henüz bağlanmadıysa sessiz geç.
    }
  }

  Future<void> _loadPower() async {
    try {
      final power = await _bridge.powerSettings();
      if (mounted) setState(() => _power = power);
    } on PlatformException {
      // Köprü henüz bağlanmadıysa sessiz geç; varsayılanlar Kotlin'inkiyle aynı.
    }
  }

  /// Pil ve boşta kapanma ayarları.
  ///
  /// İki yerden açılıyor ve ikisi de akışın içinde (kullanıcının "kurulum sayfası yok"
  /// tercihi): ağ ayarları sayfasının dibindeki özet satırı ve pil uyarısı satırı —
  /// yani kullanıcı sorunu gördüğü yerde ayarı buluyor. Yeni bir AppBar ikonu yok.
  Future<void> _openPower() async {
    final saved = await showPowerSettingsSheet(context, _bridge, _power);
    if (!mounted) return;
    await _loadPower();
    if (saved && mounted) _say('Güç ayarları kaydedildi');
  }

  /// Alt sayfa en fazla bir kez. `markBatteryPromptShown` **açılmadan önce** yazılıyor:
  /// sonra yazılsa, kullanıcı sayfayı kapatmadan uygulamayı arka plana atınca bir
  /// sonraki nabız ikinci bir sayfa daha açardı.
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
      // Kaydedilemese bile sayfayı açmak doğru; kart zaten hatırlatmaya devam ediyor.
    }
    if (mounted) await showBatterySheet(context, _bridge, _setup);
  }

  /// Başlat — **izin burada isteniyor**, uygulamanın önünde bir kapıda değil.
  Future<void> _start() async {
    if (!await ensureNearbyPermission(context, _bridge)) return;
    try {
      await _bridge.startGroup();
    } on PlatformException catch (e) {
      _say('Başlatılamadı: ${e.message}');
    }
  }

  Future<void> _stop() async {
    try {
      await _bridge.stopGroup();
    } on PlatformException catch (e) {
      _say('Durdurulamadı: ${e.message}');
    }
  }

  Future<void> _openSettings(bool groupLive) async {
    final GroupSettings settings;
    try {
      settings = await _bridge.settings();
    } on PlatformException catch (e) {
      _say('Ayarlar okunamadı: ${e.message}');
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
        _say(groupLive ? 'Kaydedildi — grup yeniden kuruluyor' : 'Kaydedildi');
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
        title: const Text('Veri sayacını sıfırla'),
        content: const Text(
          'Kurulumdan beri taşınan toplam sıfırlanacak. Geri alınamaz.',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(context).pop(false),
            child: const Text('Vazgeç'),
          ),
          FilledButton(
            onPressed: () => Navigator.of(context).pop(true),
            child: const Text('Sıfırla'),
          ),
        ],
      ),
    );
    if (confirmed != true) return;
    try {
      // Sıfırlanmış durumu cevabın kendisinden alıyoruz: bir sonraki tiki beklemek
      // ekranda eski toplamı iki saniye daha gösterirdi.
      final state = await _bridge.resetUsage();
      if (mounted) setState(() => _usage = state);
    } on PlatformException catch (e) {
      _say('Sıfırlanamadı: ${e.message}');
    }
  }

  void _say(String message) {
    if (!mounted) return;
    ScaffoldMessenger.of(
      context,
    ).showSnackBar(SnackBar(content: Text(message)));
  }

  /// Hücresel ipucunu göstermek için yeterince beklendi mi (bkz. [_activeSince]).
  bool get _cellularSettled {
    final since = _activeSince;
    return since != null &&
        DateTime.now().difference(since) > const Duration(seconds: 5);
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        title: const Text('Proxcell'),
        actions: [
          if (widget.onThemeMode != null)
            PopupMenuButton<ThemeMode>(
              tooltip: 'Tema',
              icon: Icon(switch (widget.themeMode) {
                ThemeMode.light => Icons.light_mode_outlined,
                ThemeMode.dark => Icons.dark_mode_outlined,
                ThemeMode.system => Icons.brightness_auto_outlined,
              }),
              initialValue: widget.themeMode,
              onSelected: widget.onThemeMode,
              itemBuilder: (_) => const [
                PopupMenuItem(value: ThemeMode.system, child: Text('Sistem')),
                PopupMenuItem(value: ThemeMode.light, child: Text('Aydınlık')),
                PopupMenuItem(value: ThemeMode.dark, child: Text('Karanlık')),
              ],
            ),
          IconButton(
            onPressed: () => _openSettings(_usage?.isActive ?? false),
            icon: const Icon(Icons.tune_rounded),
            tooltip: 'Ağ adı ve parola',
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
                  // İçerik az olduğunda dikeyde ortalanıyor, çoğaldığında kayıyor:
                  // `minHeight` görünür yüksekliğe eşitlenince `Column` boşluğu
                  // paylaştırabiliyor. Düz bir `SingleChildScrollView`'da her şey
                  // yukarı yapışıyordu ve ekranın yarısı boş kalıyordu.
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
                                  // Sayaçlar akışta yok, nabızda geliyor.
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

/// `getState` nabzı. İki saniye: sayaç akıcı görünüyor ama köprü çağrısı seyrek kalıyor
/// (§7, "seyrek arayüz güncellemesi").
const Duration _pollInterval = Duration(seconds: 2);

/// Ekranın tek bakışta cevabı: **çalışıyor mu, çalışmıyorsa neden.**
///
/// Eski ekranda bu bilgi üç ayrı karta (`_StatusBadge`, `_ProxyCard`, `_ErrorCard`)
/// dağılmıştı ve üçü aynı anda görünebiliyordu. Burada tek bir yüzey var: büyük durum
/// halkası, tek cümlelik gerekçe, ve varsa çözüm düğmesi.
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
  /// Dış halkanın "nefesi" — yalnız tünel hazırken ve kuruluyorken dönüyor; kapalıyken
  /// durağan (§7: boşta arayüz de boşta).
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
    final pulsing = state.status == EngineStatus.starting ||
        (state.status == EngineStatus.active && ready);
    if (pulsing && !_breath.isAnimating) {
      _breath.repeat(reverse: true);
    } else if (!pulsing && _breath.isAnimating) {
      _breath.stop();
    }

    final (label, color, icon) = switch (state.status) {
      EngineStatus.idle => ('Kapalı', scheme.outline, Icons.power_settings_new_rounded),
      EngineStatus.starting => (
        'Kuruluyor…',
        colors.warning,
        Icons.wifi_tethering,
      ),
      EngineStatus.active when ready => (
        'Tünel hazır',
        colors.success,
        Icons.lock_outline_rounded,
      ),
      EngineStatus.active => (
        'Tünel hazır değil',
        scheme.error,
        Icons.error_outline_rounded,
      ),
      EngineStatus.failed => (
        'Hata',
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

  /// Tek cümlelik gerekçe. Sıra teşhis sırası: grup yoksa proxy'nin durumu önemsiz,
  /// dinleyici yoksa hücreselin durumu önemsiz.
  String get _detail {
    switch (state.status) {
      case EngineStatus.idle:
        // Kendiliğinden kapandıysa **niçin** kapandığı burada duruyor. Etiket yine
        // "Kapalı" (gri): boşta kapanma ve pil eşiği hata değil, uygulanmış politika.
        return state.closeReason ??
            'Erişim noktası kapalı. Dizüstü bağlanamaz.';
      case EngineStatus.starting:
        return 'Grup kuruluyor, birkaç saniye sürebilir.';
      case EngineStatus.failed:
        return state.errorMessage ?? 'Bilinmeyen hata.';
      case EngineStatus.active:
        if (state.isTunnelReady) {
          final devices = state.connectedDeviceCount == 0
              ? 'Bağlı cihaz yok'
              : '${state.connectedDeviceCount} cihaz bağlı';
          // Proxy ayarı uyarısı aşağıdaki kurulum kartına geçti (11.12).
          return devices;
        }
        return _fault;
    }
  }

  String get _fault {
    if (state.proxyStatus == ProxyStatus.failed) {
      return 'Dinleyici açılamadı: ${state.proxyErrorMessage ?? "bilinmeyen hata"}';
    }
    if (state.proxyStatus != ProxyStatus.listening) {
      return 'Dinleyici henüz açık değil.';
    }
    if (!state.cellularReady) {
      // cellularInterface'in asıl işi bu satır: "internet çalışmıyor"u adb kablosu
      // olmadan, ekranda okunabilir bir şeye çeviriyor (§4.4).
      final iface = state.cellularInterface;
      final base =
          'Hücresel ağ yok — dış bağlantılar açılamıyor.'
          '${iface == null ? "" : " Arayüz: $iface."}';
      // "Veri kapalı" ile "sinyal yok" ayrımı ek izin olmadan güvenilir okunamıyor:
      // cümle bu yüzden "olabilir" diyor.
      return cellularSettled ? '$base Hücresel veri kapalı olabilir.' : base;
    }
    return 'Grup ayakta değil.';
  }

  /// Hangi hatanın hangi ekranı açtığı. Düğme `errorCode`'dan seçiliyor, mesaj
  /// metninden değil: metin değişir, kod değişmez. `unsupported` ve `channelLost`
  /// bilerek düğmesiz — birincisinin çözümü yok, ikincisinin çözümü zaten Başlat.
  _Remedy? get _remedy {
    if (state.status == EngineStatus.failed) {
      return switch (state.errorCode) {
        EngineErrorCode.wifiOff => _Remedy("Wi-Fi'ı aç", bridge.openWifiPanel),
        EngineErrorCode.busy => _Remedy(
          'Wi-Fi ayarlarını aç',
          bridge.openWifiPanel,
        ),
        EngineErrorCode.permission => _Remedy(
          'Ayarları aç',
          bridge.openAppSettings,
        ),
        EngineErrorCode.unsupported ||
        EngineErrorCode.channelLost ||
        EngineErrorCode.unknown => null,
      };
    }
    // Hücresel yoksa çözüm internet paneli — veri anahtarı ve sinyal orada görünüyor.
    final cellularFault =
        state.isActive &&
        state.proxyStatus == ProxyStatus.listening &&
        !state.cellularReady;
    if (cellularFault && cellularSettled) {
      return _Remedy('İnternet ayarlarını aç', bridge.openInternetPanel);
    }
    return null;
  }
}

/// Bir hatanın çözüm düğmesi.
class _Remedy {
  const _Remedy(this.label, this.onPressed);

  final String label;
  final VoidCallback onPressed;
}

/// Dizüstünü bağlamak için gereken her şey — **tek kart.**
///
/// Eskiden ikiye bölünmüştü (`_Credentials` ağ bilgisini, `_ProxyCard` proxy adreslerini
/// taşıyordu) ama kullanıcı açısından ikisi aynı iş: "dizüstüne ne yazacağım".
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
              _CopyRow(label: 'Ağ adı', value: state.ssid!),
            if (state.passphrase != null) ...[
              const Divider(height: 24),
              _CopyRow(label: 'Parola', value: state.passphrase!, mono: true),
            ],
            // HTTP portu ayaktaysa dizüstü adımları ayrı kartta ([_LaptopSetupCard]).
            // Burada yalnız yarım çalışma kalıyor: SOCKS5 var, HTTP (ve PAC) yok.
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
                // Yarım çalışmayı gizlemiyoruz: SOCKS5 ayakta ama HTTP portu (ve onunla
                // kurulum sayfası) yok.
                Text(
                  'HTTP portu açılamadı — başka bir uygulama tutuyor olabilir. '
                  'SOCKS5 çalışmaya devam ediyor.',
                  style: theme.textTheme.bodySmall?.copyWith(
                    color: theme.colorScheme.error,
                  ),
                ),
              ],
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

/// Dizüstüne ne yapılacağı — **uygulamanın içinde**, bir web sitesine yollamadan.
///
/// 11.12'de kullanıcı isteğiyle eklendi: önceki hali "tarayıcıda şu adresi aç" diyip
/// adımları telefonun sunduğu sayfaya bırakıyordu; kullanıcı bir sayfanın adresini bilmek
/// zorunda kalıyordu. Artık adımlar burada ve yazılacak tek şey `http://IP:PORT` — kök,
/// tarayıcı olmayan isteğe PAC veriyor (`SetupPages.respond`).
///
/// Dizüstü proxy'den geçmeye başlayınca (nabızdaki `activeConnections` > 0) tek satıra
/// iniyor: kurulum bir kez yapılır, sonra yer kaplamamalı.
class _LaptopSetupCard extends StatefulWidget {
  const _LaptopSetupCard({required this.state, required this.flowing});

  final EngineState state;

  /// Dizüstü proxy'den geçiyor mu — [_HotspotScreenState._usage] nabzından.
  final bool flowing;

  @override
  State<_LaptopSetupCard> createState() => _LaptopSetupCardState();
}

enum _Os { mac, windows, linux }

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
          title: const Text('Dizüstü telefondan geçiyor'),
          trailing: TextButton(
            onPressed: () => setState(() => _expanded = true),
            child: const Text('Kurulum'),
          ),
        ),
      );
    }

    final steps = switch (_os) {
      _Os.mac => const [
        'Sistem Ayarları › Wi-Fi › bu ağın yanındaki Ayrıntılar',
        "Proxy'ler › Otomatik proxy yapılandırması'nı aç",
        'URL kutusuna aşağıdaki adresi yaz, Tamam',
      ],
      _Os.windows => const [
        'Ayarlar › Ağ ve İnternet › Proxy',
        'Kurulum betiği kullan › Ayarla',
        'Betik adresine aşağıdaki adresi yaz, Kaydet',
      ],
      _Os.linux => const [
        'Ayarlar › Ağ › Ağ Vekil Sunucusu',
        'Otomatik seç',
        'Yapılandırma URL’sine aşağıdaki adresi yaz',
      ],
    };

    return Card(
      margin: EdgeInsets.zero,
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text('Dizüstünü ayarla', style: theme.textTheme.titleMedium),
            const SizedBox(height: 2),
            Text(
              state.connectedDeviceCount > 0
                  ? 'Bir kez yapılır. Ev ağına dönünce kapatman gerekmez.'
                  : 'Önce dizüstünü yukarıdaki ağa bağla. Bir kez yapılır.',
              style: theme.textTheme.bodySmall,
            ),
            const SizedBox(height: 12),
            SizedBox(
              width: double.infinity,
              child: SegmentedButton<_Os>(
                showSelectedIcon: false,
                segments: const [
                  ButtonSegment(value: _Os.mac, label: Text('Mac')),
                  ButtonSegment(value: _Os.windows, label: Text('Windows')),
                  ButtonSegment(value: _Os.linux, label: Text('Linux')),
                ],
                selected: {_os},
                onSelectionChanged: (s) => setState(() => _os = s.first),
              ),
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
            Text('Kolay kurulum adresi', style: theme.textTheme.labelMedium),
            const SizedBox(height: 6),
            Container(
              width: double.infinity,
              padding: const EdgeInsets.symmetric(vertical: 12, horizontal: 14),
              decoration: BoxDecoration(
                color: context.appColors.surface2,
                borderRadius: BorderRadius.circular(14),
              ),
              // Bölünmüş bir adres yanlış yazılıyor: tek satır, gerekirse küçülerek.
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
                title: Text('Elle kurulum', style: theme.textTheme.titleSmall),
                subtitle: Text(
                  'Otomatik adres çalışmazsa ya da uygulaman sistem ayarını '
                  'okumuyorsa',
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
                  child: const Text('Gizle'),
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
              content: Text('$label kopyalandı'),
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

/// Muafiyet alınmadığı sürece duran hatırlatma — kurulum sayfasının yerini alan satır.
///
/// §7 savunma katmanı 2 muafiyeti "opsiyonel ayar değil" diye yazıyor; alt sayfa bir kez
/// soruyor, bu satır da ondan sonra görünür kalıyor. Muafiyetsiz bir proxy'nin
/// öldürülmesi tam olarak §7'nin sessiz başarısızlığı.
class _BatteryChip extends StatelessWidget {
  const _BatteryChip({required this.onOpen});

  final VoidCallback onOpen;

  @override
  Widget build(BuildContext context) => _NoticeRow(
    icon: Icons.battery_saver_outlined,
    message: 'Telefon tüneli uyutabilir — pil izni verilmedi',
    onOpen: onOpen,
  );
}

/// Pil azaldı — ayar sayfasına götüren satır.
///
/// **Metin native taraftan geliyor** (`BatteryPolicy.note`): eşiği ve "şarjda ama pil
/// düşüyor" kuralını bilen taraf orası. Burada eşik karşılaştırması yapmak kuralın
/// kopyasını iki yerde tutmak olurdu. İkisi aynı anda görünebilir: biri "telefon tüneli
/// uyutabilir", diğeri "tünel kendiliğinden kapanacak".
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

/// Ortak uyarı satırı: amber tonlu, kenarsız, dokunulabilir.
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
              Icon(Icons.chevron_right, color: theme.colorScheme.onSurfaceVariant),
            ],
          ),
        ),
      ),
    );
  }
}

/// Taşınan veri — **tek satır.**
///
/// **Neden iki sayı.** Oturum değeri teşhis için ("şu indirme gerçekten proxy'den mi
/// geçti"), kalıcı toplam ise projenin asıl sorusu için ("bu pakette ne kadar yaktım").
/// Değerler akıştan değil `getState`ten geliyor (§7).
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
          stat('Bu oturum', state == null ? '—' : formatBytes(state.sessionBytes)),
          stat('Toplam', state == null ? '—' : formatBytes(state.totalBytes)),
          IconButton(
            onPressed: onReset,
            icon: const Icon(Icons.restart_alt_rounded, size: 20),
            color: theme.colorScheme.onSurfaceVariant,
            tooltip: 'Toplam sayacı sıfırla',
          ),
        ],
      ),
    );
  }
}

/// Ekranın tek birincil eylemi, dipte sabit.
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
    // Aktifken vurgu durum göstergesinde; Durdur nötr ve kenar çizgili kalıyor.
    if (state.isActive) {
      return OutlinedButton.icon(
        onPressed: onStop,
        style: OutlinedButton.styleFrom(minimumSize: size),
        icon: const Icon(Icons.stop_rounded),
        label: const Text('Durdur'),
      );
    }
    return FilledButton.icon(
      onPressed: state.isBusy ? null : onStart,
      style: FilledButton.styleFrom(minimumSize: size),
      icon: const Icon(Icons.play_arrow_rounded),
      label: Text(state.isBusy ? 'Kuruluyor…' : 'Başlat'),
    );
  }
}
