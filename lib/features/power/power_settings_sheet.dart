import 'package:flutter/material.dart';

import '../../core/bridge/native_bridge.dart';
import '../../core/models/group_settings.dart';
import '../../core/models/power_settings.dart';

/// Boşta kapanma ve pil eşikleri — ikinci alt sayfa.
///
/// **Niçin ayrı sayfa, `GroupSettingsSheet`'e bölüm değil.** O sayfa tek Kaydet düğmeli
/// bir form ve kaydetmek **grubu yeniden kuruyor**: bağlı dizüstü düşüyor, sayfa bunu
/// önceden yazıyor. Yarısı dizüstünü düşüren, yarısı düşürmeyen tek bir Kaydet düğmesi
/// kullanıcıya açıklanamaz.
///
/// **Metin alanı yok** — bu yüzden ekranda doğrulama hatası yolu da neredeyse hiç
/// oluşmuyor (SSID önekinin kilitli olmasıyla aynı felsefe): süre kümeden seçiliyor,
/// eşikler kaydırıcıyla ve sınırları native taraftan geliyor. Yine de native doğrulama
/// mesajı gösteriliyor — `stop < warn` kuralı iki kaydırıcının birlikte ihlal edebildiği
/// tek şey.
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
        _error = 'Kaydedilemedi: $e';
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
            Text('Pil ve boşta kapanma', style: theme.textTheme.titleLarge),
            const SizedBox(height: 24),

            Text('Boşta kapanma', style: theme.textTheme.titleSmall),
            const SizedBox(height: 8),
            // Kümeden seçim: serbest sayı "3 dakika" gibi kullanılamaz bir değere
            // kapı açardı ve native taraf onu reddediyor.
            SegmentedButton<int>(
              segments: [
                for (final choice in settings.idleChoices)
                  ButtonSegment<int>(
                    value: choice,
                    label: Text(choice == 0 ? 'Kapalı' : '$choice dk'),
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
                  ? 'Erişim noktası trafik olmasa da açık kalır. Pilin en büyük '
                        'kalemi budur.'
                  : 'Trafik olmadığında erişim noktası kapanır. Kapanmadan 2 dakika '
                        'önce bildirim gelir. Sessiz kalan SSH oturumları da düşer.',
              style: theme.textTheme.bodySmall,
            ),

            const SizedBox(height: 28),
            Text('Pil eşikleri', style: theme.textTheme.titleSmall),
            const SizedBox(height: 4),
            _PercentSlider(
              label: 'Uyarı',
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
              label: 'Kapanma',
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
              'Şarjdayken ve pil gerçekten düşmüyorken bu kurallar uygulanmaz — '
              'telefon dizüstünü beslerken pil düşmeye devam ederse uygulanır.',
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
                    child: const Text('Vazgeç'),
                  ),
                ),
                const SizedBox(width: 12),
                Expanded(
                  child: FilledButton(
                    onPressed: _saving ? null : _save,
                    child: Text(_saving ? 'Kaydediliyor…' : 'Kaydet'),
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

/// Yüzde kaydırıcısı; **en soldaki durak "Kapalı"**.
///
/// Sıfır ayrı bir anahtarla değil kaydırıcının içinde: iki eşik için iki ek anahtar
/// sayfayı dört kontrole çıkarırdı ve "kapalı" zaten eşiğin doğal uç hali.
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
    // **Adım 1 puan, 5 değil.** Beşli adım `min`in beşin katı olmadığı halde bozuluyordu:
    // kapanma eşiği 3-30 aralığında `divisions` 6.4'e düşüp 6'ya yuvarlanıyor ve
    // duraklar 3.33 / 8.67 gibi değerlere oturuyordu. Bir puanlık ızgara hem her aralıkta
    // temiz hem yüzde seçmek için fazlasıyla keskin.
    final sliderMin = (min - 1).toDouble();
    final off = value < min;
    final text = off ? 'Kapalı' : '%${value.round()}';
    return Row(
      children: [
        SizedBox(width: 76, child: Text(label, style: theme.textTheme.bodyMedium)),
        Expanded(
          child: Slider(
            // Kapalı hali kaydırıcıda min'in bir puan solunda duruyor: iki eşik için iki
            // ek anahtar sayfayı dört kontrole çıkarırdı.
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
