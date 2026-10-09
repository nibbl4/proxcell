import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../core/bridge/native_bridge.dart';
import '../../core/models/engine_state.dart';
import '../../core/models/group_settings.dart';
import '../../core/models/setup_status.dart';
import '../../shared/format.dart';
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
  const HotspotScreen({super.key});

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
    final saved = await showModalBottomSheet<bool>(
      context: context,
      isScrollControlled: true,
      builder: (_) => GroupSettingsSheet(
        settings: settings,
        bridge: _bridge,
        groupLive: groupLive,
      ),
    );
    if (saved == true && mounted) {
      _say(groupLive ? 'Kaydedildi — grup yeniden kuruluyor' : 'Kaydedildi');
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
class _StatusHero extends StatelessWidget {
  const _StatusHero({
    required this.state,
    required this.cellularSettled,
    required this.bridge,
  });

  final EngineState state;
  final bool cellularSettled;
  final NativeBridge bridge;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;
    final ready = state.isTunnelReady;

    final (label, color, icon) = switch (state.status) {
      EngineStatus.idle => ('Kapalı', scheme.outline, Icons.wifi_tethering_off),
      EngineStatus.starting => (
        'Kuruluyor…',
        scheme.tertiary,
        Icons.wifi_tethering,
      ),
      EngineStatus.active when ready => (
        'Tünel hazır',
        Colors.green.shade700,
        Icons.vpn_lock_rounded,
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
        Container(
          width: 108,
          height: 108,
          decoration: BoxDecoration(
            shape: BoxShape.circle,
            color: color.withValues(alpha: 0.12),
          ),
          child: Icon(icon, size: 48, color: color),
        ),
        const SizedBox(height: 16),
        Text(
          label,
          textAlign: TextAlign.center,
          style: theme.textTheme.headlineSmall?.copyWith(color: color),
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
        return 'Erişim noktası kapalı. Dizüstü bağlanamaz.';
      case EngineStatus.starting:
        return 'Grup kuruluyor, birkaç saniye sürebilir.';
      case EngineStatus.failed:
        return state.errorMessage ?? 'Bilinmeyen hata.';
      case EngineStatus.active:
        if (state.isTunnelReady) {
          final devices = state.connectedDeviceCount == 0
              ? 'Bağlı cihaz yok'
              : '${state.connectedDeviceCount} cihaz bağlı';
          return '$devices · proxy ayarlanmadan internet gelmez.';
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
            if (state.proxyStatus == ProxyStatus.listening &&
                state.ownerAddress != null) ...[
              const Divider(height: 24),
              // Adres ve portlar köprüden geliyor, hardcode değil.
              _CopyRow(
                label: 'SOCKS5 proxy',
                value: '${state.ownerAddress}:${state.proxyPort}',
                mono: true,
              ),
              const Divider(height: 24),
              if (state.proxyHttpPort != null)
                _CopyRow(
                  label: 'HTTP proxy (Windows, Firefox)',
                  value: '${state.ownerAddress}:${state.proxyHttpPort}',
                  mono: true,
                )
              else
                // Yarım çalışmayı gizlemiyoruz: SOCKS5 ayakta ama HTTP portu yok.
                Text(
                  'HTTP portu açılamadı — başka bir uygulama tutuyor olabilir. '
                  'SOCKS5 çalışmaya devam ediyor.',
                  style: theme.textTheme.bodySmall?.copyWith(
                    color: theme.colorScheme.error,
                  ),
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
                    fontFamily: mono ? 'monospace' : null,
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
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Card(
      margin: EdgeInsets.zero,
      color: theme.colorScheme.secondaryContainer,
      child: InkWell(
        onTap: onOpen,
        borderRadius: BorderRadius.circular(12),
        child: Padding(
          padding: const EdgeInsets.fromLTRB(16, 12, 12, 12),
          child: Row(
            children: [
              Icon(
                Icons.battery_saver_outlined,
                size: 20,
                color: theme.colorScheme.onSecondaryContainer,
              ),
              const SizedBox(width: 12),
              Expanded(
                child: Text(
                  'Telefon tüneli uyutabilir — pil izni verilmedi',
                  style: theme.textTheme.bodyMedium?.copyWith(
                    color: theme.colorScheme.onSecondaryContainer,
                  ),
                ),
              ),
              Icon(
                Icons.chevron_right,
                color: theme.colorScheme.onSecondaryContainer,
              ),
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
    return Row(
      children: [
        Icon(
          Icons.swap_vert_rounded,
          size: 20,
          color: theme.colorScheme.onSurfaceVariant,
        ),
        const SizedBox(width: 10),
        Expanded(
          child: Text(
            state == null
                ? 'Veri sayacı yükleniyor…'
                : 'Bu oturum ${formatBytes(state.sessionBytes)} · '
                      'toplam ${formatBytes(state.totalBytes)}',
            style: theme.textTheme.bodyMedium,
          ),
        ),
        IconButton(
          onPressed: onReset,
          icon: const Icon(Icons.restart_alt_rounded, size: 20),
          tooltip: 'Toplam sayacı sıfırla',
        ),
      ],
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
    final style = FilledButton.styleFrom(
      minimumSize: const Size.fromHeight(56),
      textStyle: Theme.of(context).textTheme.titleMedium,
    );

    if (state.isActive) {
      return FilledButton.tonalIcon(
        onPressed: onStop,
        style: style,
        icon: const Icon(Icons.stop_rounded),
        label: const Text('Durdur'),
      );
    }
    return FilledButton.icon(
      onPressed: state.isBusy ? null : onStart,
      style: style,
      icon: const Icon(Icons.play_arrow_rounded),
      label: Text(state.isBusy ? 'Kuruluyor…' : 'Başlat'),
    );
  }
}
