import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../core/bridge/native_bridge.dart';
import '../../core/models/engine_state.dart';
import '../../core/models/group_settings.dart';
import '../../core/models/setup_status.dart';
import '../../shared/format.dart';
import '../setup/setup_steps_screen.dart';
import 'group_settings_sheet.dart';

/// Kontrol ekranı: başlat/durdur, bağlantı bilgileri, tünel durumu, veri sayacı.
///
/// **İki veri yolu var ve karıştırılmamalı (ARCHITECTURE.md §3, §7).** Durum akışı
/// ([NativeBridge.state]) olay güdümlü ve nadir: başlat, durdur, ağ flap'i. Bayt
/// sayaçları akışta **yok** — bir sayfa yüklemede binlerce kez değişiyorlar ve olay
/// başına yayın §7'nin "seyrek arayüz güncellemesi" maddesini ihlal ederdi. O yüzden
/// sayaçlar [_pollUsage] ile çekiliyor ve yalnız ekran ön plandayken.
///
/// İstemci listesi ve canlı hız hâlâ Aşama 5'e ait.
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

  /// Kurulum adımları (§7 savunma katmanı 2). Sayaçlar gibi **nabızla çekilmiyor**:
  /// muafiyet yalnızca kullanıcı sistem ekranına gidip geldiğinde değişiyor, o yüzden
  /// açılışta ve her öne dönüşte bir kez okunuyor.
  SetupStatus _setup = SetupStatus.unknown;

  /// Grup ne zamandan beri aktif — **yalnız hücresel ipucunun bekleme penceresi için.**
  ///
  /// `CellularBinder.start()` bir `requestNetwork` dosyalıyor ve hücresel ağ saniyeler
  /// sonra gelebiliyor. O pencerede `cellularReady` zaten `false`, yani "hücresel veri
  /// kapalı olabilir" ipucunu hemen göstermek yanlış alarm olurdu. Kartın mevcut metni
  /// değişmiyor; gecikmeli olan yalnız ipucu ve çözüm düğmesi.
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
        // çizime yan etki sokmak olurdu. Nabız zaten 2 saniyede bir yeniden çiziyor,
        // yani ayrı bir timer'a gerek yok (§7, "seyrek arayüz güncellemesi").
        if (state.isActive) {
          _activeSince ??= DateTime.now();
        } else {
          _activeSince = null;
        }
      });
    } on PlatformException {
      // Motor henüz bağlanmadıysa sessiz geç: bir sonraki tik tekrar deneyecek.
    }
  }

  /// Hücresel ipucunu göstermek için yeterince beklendi mi (bkz. [_activeSince]).
  bool get _cellularSettled {
    final since = _activeSince;
    return since != null &&
        DateTime.now().difference(since) > const Duration(seconds: 5);
  }

  Future<void> _loadSetup() async {
    try {
      final setup = await _bridge.setupStatus();
      if (mounted) setState(() => _setup = setup);
    } on PlatformException {
      // Köprü henüz bağlanmadıysa sessiz geç: bir sonraki dönüşte okunur.
    }
  }

  /// Kurulum ekranına geri dönüş yolu — kart yalnız hatırlatmıyor, götürüyor.
  Future<void> _openSetup() async {
    await Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (context) => SetupStepsScreen(
          bridge: _bridge,
          onDone: () => Navigator.of(context).pop(),
        ),
      ),
    );
    await _loadSetup();
  }

  Future<void> _openSettings(bool groupLive) async {
    final GroupSettings settings;
    try {
      settings = await _bridge.settings();
    } on PlatformException catch (e) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('Ayarlar okunamadı: ${e.message}')),
      );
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
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(
            groupLive
                ? 'Kaydedildi — grup yeniden kuruluyor'
                : 'Kaydedildi',
          ),
        ),
      );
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
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('Sıfırlanamadı: ${e.message}')),
      );
    }
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Proxcell')),
      body: SafeArea(
        child: StreamBuilder<EngineState>(
          stream: _bridge.state,
          initialData: EngineState.initial,
          builder: (context, snapshot) {
            final state = snapshot.hasError
                ? EngineState.initial
                : (snapshot.data ?? EngineState.initial);
            final usage = _usage;
            return Padding(
              padding: const EdgeInsets.fromLTRB(20, 8, 20, 20),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  // Kartlar kaydırılıyor, buton dipte sabit: veri kartı ve ayar
                  // satırıyla içerik küçük ekranda taşıyordu.
                  Expanded(
                    child: SingleChildScrollView(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.stretch,
                        children: [
                          _StatusBadge(state: state),
                          // Muafiyet alınmadıkça kart duruyor: kurulum ekranı
                          // atlanabilir, adım kaybolmuyor (§7 savunma katmanı 2).
                          if (!_setup.batteryExempt) ...[
                            const SizedBox(height: 12),
                            _SetupCard(onOpen: _openSetup),
                          ],
                          const SizedBox(height: 20),
                          if (state.hasCredentials)
                            _Credentials(
                              state: state,
                              onEdit: () => _openSettings(true),
                            )
                          else
                            _SettingsRow(onEdit: () => _openSettings(false)),
                          if (state.isActive) ...[
                            const SizedBox(height: 12),
                            _ProxyCard(
                              state: state,
                              onOpenInternetPanel: _bridge.openInternetPanel,
                              cellularSettled: _cellularSettled,
                            ),
                          ],
                          if (state.status == EngineStatus.failed) ...[
                            const SizedBox(height: 12),
                            _ErrorCard(state: state, bridge: _bridge),
                          ],
                          const SizedBox(height: 12),
                          _UsageCard(usage: usage, onReset: _resetUsage),
                        ],
                      ),
                    ),
                  ),
                  const SizedBox(height: 12),
                  _Actions(state: state, bridge: _bridge),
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
/// (§7, "seyrek arayüz güncellemesi"). Kalıcı toplamın diske yazılması bundan bağımsız ve
/// daha da seyrek — o native tarafın kararı.
const Duration _pollInterval = Duration(seconds: 2);

class _StatusBadge extends StatelessWidget {
  const _StatusBadge({required this.state});

  final EngineState state;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final (label, color, icon) = switch (state.status) {
      EngineStatus.idle => ('Kapalı', scheme.outline, Icons.wifi_tethering_off),
      EngineStatus.starting => (
        'Kuruluyor…',
        scheme.tertiary,
        Icons.wifi_tethering,
      ),
      EngineStatus.active => ('Yayında', scheme.primary, Icons.wifi_tethering),
      EngineStatus.failed => ('Hata', scheme.error, Icons.error_outline),
    };

    return Row(
      children: [
        Icon(icon, color: color, size: 32),
        const SizedBox(width: 12),
        Expanded(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                label,
                style: Theme.of(
                  context,
                ).textTheme.titleLarge?.copyWith(color: color),
              ),
              if (state.isActive)
                Text(
                  state.connectedDeviceCount == 0
                      ? 'Bağlı cihaz yok'
                      : '${state.connectedDeviceCount} cihaz bağlı',
                  style: Theme.of(context).textTheme.bodySmall,
                ),
            ],
          ),
        ),
      ],
    );
  }
}

/// SSID ve parola — dizüstünü bağlamak için gereken her şey.
class _Credentials extends StatelessWidget {
  const _Credentials({required this.state, required this.onEdit});

  final EngineState state;
  final VoidCallback onEdit;

  @override
  Widget build(BuildContext context) {
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Expanded(child: _CopyRow(label: 'Ağ adı', value: state.ssid!)),
                const SizedBox(width: 8),
                IconButton(
                  onPressed: onEdit,
                  icon: const Icon(Icons.edit_outlined),
                  tooltip: 'Ağ adı ve parolayı değiştir',
                ),
              ],
            ),
            const Divider(height: 24),
            _CopyRow(label: 'Parola', value: state.passphrase!, mono: true),
            if (state.ownerAddress != null) ...[
              const Divider(height: 24),
              _CopyRow(label: 'Telefon adresi', value: state.ownerAddress!),
            ],
            if (state.band != null) ...[
              const SizedBox(height: 12),
              Text(
                'Band: ${state.band}',
                style: Theme.of(context).textTheme.bodySmall,
              ),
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

/// Grup kurulamadı — **ve mümkünse çözümü.**
///
/// Eskiden yalnız mesajı basıyordu, mesaj da ham `reasonName`'di: Wi-Fi kapalıyken
/// ekranda "Grup kurulamadı: BUSY" yazıyordu. Teşhis değil yanıltma — üstelik bu tuzak
/// PROGRESS'in kontrol listesinde zaten yazılıydı, yani *biz* biliyorduk, kullanıcı
/// bilmiyordu. Artık cümle insan dilinde ve yanında onu çözen düğme duruyor.
///
/// Düğme `errorCode`'dan seçiliyor, mesaj metninden değil: metin değişir, kod değişmez.
class _ErrorCard extends StatelessWidget {
  const _ErrorCard({required this.state, required this.bridge});

  final EngineState state;
  final NativeBridge bridge;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final remedy = _remedy;
    return Card(
      color: scheme.errorContainer,
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(
              state.errorMessage ?? 'Bilinmeyen hata',
              style: TextStyle(color: scheme.onErrorContainer),
            ),
            if (remedy != null) ...[
              const SizedBox(height: 12),
              OutlinedButton(
                onPressed: remedy.onPressed,
                child: Text(remedy.label),
              ),
            ],
          ],
        ),
      ),
    );
  }

  /// Hangi hatanın hangi ekranı açtığı. `unsupported` ve `channelLost` bilerek
  /// düğmesiz: birincisinin çözümü yok, ikincisinin çözümü zaten dipteki Başlat.
  _Remedy? get _remedy => switch (state.errorCode) {
    EngineErrorCode.wifiOff => _Remedy("Wi-Fi'ı aç", bridge.openWifiPanel),
    EngineErrorCode.busy => _Remedy('Wi-Fi ayarlarını aç', bridge.openWifiPanel),
    EngineErrorCode.permission => _Remedy('Ayarları aç', bridge.openAppSettings),
    EngineErrorCode.unsupported ||
    EngineErrorCode.channelLost ||
    EngineErrorCode.unknown => null,
  };
}

/// Bir hatanın çözüm düğmesi.
class _Remedy {
  const _Remedy(this.label, this.onPressed);

  final String label;
  final VoidCallback onPressed;
}

/// Muafiyet alınmadığı sürece duran hatırlatma — ve oraya götüren yol.
///
/// §7 savunma katmanı 2 muafiyeti "opsiyonel ayar değil, kurulum adımı" diye yazıyor.
/// Kurulum ekranı atlanabiliyor ama adım burada görünür kalıyor: muafiyetsiz bir
/// proxy'nin öldürülmesi tam olarak §7'nin sessiz başarısızlığı — dizüstü internetini
/// kaybediyor, kullanıcı anında fark etmiyor.
class _SetupCard extends StatelessWidget {
  const _SetupCard({required this.onOpen});

  final VoidCallback onOpen;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Card(
      margin: EdgeInsets.zero,
      color: theme.colorScheme.secondaryContainer,
      child: Padding(
        padding: const EdgeInsets.fromLTRB(16, 12, 8, 12),
        child: Row(
          children: [
            Icon(
              Icons.battery_alert_outlined,
              color: theme.colorScheme.onSecondaryContainer,
            ),
            const SizedBox(width: 12),
            Expanded(
              child: Text(
                'Pil optimizasyonu muafiyeti verilmedi — telefon tüneli '
                'uyutabilir.',
                style: theme.textTheme.bodyMedium?.copyWith(
                  color: theme.colorScheme.onSecondaryContainer,
                ),
              ),
            ),
            TextButton(onPressed: onOpen, child: const Text('Kur')),
          ],
        ),
      ),
    );
  }
}

/// Tünel hazır mı — ve hazır değilse **neden**.
///
/// ARCHITECTURE.md §7 uygulamanın işini "sessiz başarısızlığı önlemek" diye tanımlıyor:
/// proxy ölünce dizüstü internetini kaybeder ama kullanıcı anında anlamaz. Aşama 2'nin
/// o borcu ödediği yer bu kart.
///
/// Üç koşulun hepsi gerekiyor (`isTunnelReady`): grup ayakta + dinleyici açık +
/// hücresel referans geçerli. Biri düştüyse kart hangisi olduğunu söylüyor — "çalışmıyor"
/// demek teşhis değil.
class _ProxyCard extends StatelessWidget {
  const _ProxyCard({
    required this.state,
    required this.onOpenInternetPanel,
    required this.cellularSettled,
  });

  final EngineState state;

  final VoidCallback onOpenInternetPanel;

  /// Hücresel ipucunu göstermek için grup yeterince uzun süre ayakta mı
  /// (`_HotspotScreenState._activeSince`).
  final bool cellularSettled;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final ready = state.isTunnelReady;
    final fault = _fault;

    return Card(
      color: ready ? null : scheme.errorContainer,
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(
                  ready ? Icons.vpn_lock_rounded : Icons.error_outline_rounded,
                  size: 18,
                  color: ready ? null : scheme.onErrorContainer,
                ),
                const SizedBox(width: 8),
                Text(
                  ready ? 'Tünel hazır' : 'Tünel hazır değil',
                  style: Theme.of(context).textTheme.titleSmall?.copyWith(
                    color: ready ? null : scheme.onErrorContainer,
                  ),
                ),
              ],
            ),
            const SizedBox(height: 12),
            if (ready) ...[
              // Dizüstüne elle girilecek satırlar. Adres ve portlar köprüden geliyor,
              // hardcode değil.
              _CopyRow(
                label: 'SOCKS5 proxy',
                value: '${state.ownerAddress}:${state.proxyPort}',
                mono: true,
              ),
              const SizedBox(height: 8),
              if (state.proxyHttpPort != null)
                _CopyRow(
                  label: 'HTTP proxy',
                  value: '${state.ownerAddress}:${state.proxyHttpPort}',
                  mono: true,
                )
              else
                // Yarım çalışmayı gizlemiyoruz: SOCKS5 ayakta ama HTTP portu yok.
                Text(
                  'HTTP portu açılamadı — başka bir uygulama tutuyor olabilir. '
                  'SOCKS5 çalışmaya devam ediyor.',
                  style: Theme.of(context).textTheme.bodySmall?.copyWith(
                    color: scheme.error,
                  ),
                ),
            ] else ...[
              Text(
                fault,
                style: TextStyle(color: scheme.onErrorContainer),
              ),
              // Hücresel yoksa tek olası sebep veri anahtarı değil (sinyal de olabilir)
              // ve uygulama ikisini ek izin almadan güvenilir ayıramıyor — cümle bu
              // yüzden "olabilir" diyor. Doğrulanamayan şeyi doğrulanmış gibi yazmamak
              // Adım 1'in Samsung uyku adımındaki disiplinin aynısı.
              if (_cellularFault && cellularSettled) ...[
                const SizedBox(height: 8),
                Text(
                  'Hücresel veri kapalı olabilir — panelde veri anahtarını ve '
                  'sinyali görebilirsin.',
                  style: Theme.of(context).textTheme.bodySmall?.copyWith(
                    color: scheme.onErrorContainer,
                  ),
                ),
                const SizedBox(height: 8),
                OutlinedButton(
                  onPressed: onOpenInternetPanel,
                  child: const Text('İnternet ayarlarını aç'),
                ),
              ],
            ],
            const SizedBox(height: 12),
            Text(
              ready
                  // §6: proxy ayarlanmadan internet gelmemesi doğru davranış.
                  // Yazılmazsa regresyon gibi okunur.
                  ? 'macOS: sistem SOCKS ayarına ilk adresi gir. '
                        'Windows ve Firefox: HTTP/HTTPS proxy alanlarına ikinci adresi. '
                        'Proxy ayarlanmadan internet gelmez.'
                  : 'Bu haldeyken dizüstü internete çıkamaz.',
              style: Theme.of(context).textTheme.bodySmall?.copyWith(
                color: ready ? null : scheme.onErrorContainer,
              ),
            ),
          ],
        ),
      ),
    );
  }

  /// Düşen koşul hücresel mi — ipucu ve düğme yalnız o zaman çıkıyor. Sıra [_fault]
  /// ile aynı: dinleyici açık değilse hücreselin durumu zaten önemsiz.
  bool get _cellularFault =>
      state.proxyStatus == ProxyStatus.listening && !state.cellularReady;

  /// Üç koşuldan **hangisi** düştü. Sıra teşhis sırası: dinleyici yoksa hücresel
  /// referansın durumu zaten önemsiz.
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
      return 'Hücresel ağ yok — dış bağlantılar açılamıyor.'
          '${state.cellularInterface == null ? "" : " Arayüz: ${state.cellularInterface}."}';
    }
    return 'Grup ayakta değil.';
  }
}

class _Actions extends StatelessWidget {
  const _Actions({required this.state, required this.bridge});

  final EngineState state;
  final NativeBridge bridge;

  @override
  Widget build(BuildContext context) {
    if (state.isActive) {
      return OutlinedButton.icon(
        onPressed: bridge.stopGroup,
        icon: const Icon(Icons.stop_rounded),
        label: const Text('Durdur'),
      );
    }
    return FilledButton.icon(
      onPressed: state.isBusy ? null : bridge.startGroup,
      icon: const Icon(Icons.play_arrow_rounded),
      label: Text(state.isBusy ? 'Kuruluyor…' : 'Erişim noktasını başlat'),
    );
  }
}

/// Grup yokken ayarlara giden satır.
///
/// Ad ve parola grup ayakta değilken de düzenlenebilir olmalı: kullanıcı dizüstünü
/// bağlamadan önce parolayı belirlemek isteyebilir ve o sırada ekranda bilgi kartı yok.
class _SettingsRow extends StatelessWidget {
  const _SettingsRow({required this.onEdit});

  final VoidCallback onEdit;

  @override
  Widget build(BuildContext context) {
    return Card(
      child: ListTile(
        leading: const Icon(Icons.wifi_password_outlined),
        title: const Text('Ağ adı ve parola'),
        subtitle: const Text('Başlatmadan önce değiştirebilirsin'),
        trailing: const Icon(Icons.chevron_right),
        onTap: onEdit,
      ),
    );
  }
}

/// Taşınan veri: bu oturum ve kurulumdan beri toplam.
///
/// **Neden iki sayı.** Oturum değeri teşhis için ("şu indirme gerçekten proxy'den mi
/// geçti"), kalıcı toplam ise projenin asıl sorusu için ("bu pakette ne kadar yaktım").
/// İkisi ayrı kaynaklardan geliyor: oturum `start()`'ta sıfırlanıyor, toplam
/// `SharedPreferences`'ta yaşıyor ve süreç ölse de duruyor.
///
/// Değerler **akıştan değil** `getState`ten; akış olayları sayaç taşımıyor (§7).
class _UsageCard extends StatelessWidget {
  const _UsageCard({required this.usage, required this.onReset});

  final EngineState? usage;
  final VoidCallback onReset;

  @override
  Widget build(BuildContext context) {
    final state = usage;
    final theme = Theme.of(context);
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                const Icon(Icons.data_usage_rounded, size: 18),
                const SizedBox(width: 8),
                Expanded(
                  child: Text('Taşınan veri', style: theme.textTheme.titleSmall),
                ),
                if (state != null && state.totalBytes > 0)
                  TextButton(onPressed: onReset, child: const Text('Sıfırla')),
              ],
            ),
            const SizedBox(height: 12),
            if (state == null)
              // Motor henüz cevap vermedi. "0 B" yazmak yanlış bilgi olurdu.
              Text('Ölçülüyor…', style: theme.textTheme.bodySmall)
            else ...[
              _UsageRow(
                label: 'Bu oturum',
                total: state.sessionBytes,
                up: state.sessionUp,
                down: state.sessionDown,
                emphasize: false,
              ),
              const Divider(height: 20),
              _UsageRow(
                label: 'Toplam',
                total: state.totalBytes,
                up: state.totalUp,
                down: state.totalDown,
                emphasize: true,
              ),
              if (state.activeConnections > 0) ...[
                const SizedBox(height: 12),
                Text(
                  '${state.activeConnections} açık bağlantı',
                  style: theme.textTheme.bodySmall,
                ),
              ],
            ],
          ],
        ),
      ),
    );
  }
}

class _UsageRow extends StatelessWidget {
  const _UsageRow({
    required this.label,
    required this.total,
    required this.up,
    required this.down,
    required this.emphasize,
  });

  final String label;
  final int total;
  final int up;
  final int down;
  final bool emphasize;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Row(
      crossAxisAlignment: CrossAxisAlignment.end,
      children: [
        Expanded(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(label, style: theme.textTheme.bodySmall),
              const SizedBox(height: 2),
              Text(
                formatBytes(total),
                style: emphasize
                    ? theme.textTheme.headlineSmall
                    : theme.textTheme.titleMedium,
              ),
            ],
          ),
        ),
        // Yön kırılımı teşhis için: yalnız indirme varsa yükleme yolu çalışmıyor demek.
        Text(
          '↓ ${formatBytes(down)}   ↑ ${formatBytes(up)}',
          style: theme.textTheme.bodySmall,
        ),
      ],
    );
  }
}
