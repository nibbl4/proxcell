import 'package:flutter/material.dart';

import '../../core/bridge/native_bridge.dart';
import '../../core/models/group_settings.dart';

/// Ağ adı ve parolayı düzenleme formu.
///
/// **Doğrulama burada yapılmıyor.** Kuralları dayatan taraf `WifiP2pConfig` (SSID'nin
/// `DIRECT-` öneki, 32 baytlık sınır, WPA2'nin 8-63 karakteri); kuralın kopyasını ekranda
/// tutmak iki yerin zamanla ayrışması demek. Form yalnız uzunluk sınırını alana veriyor,
/// kararı native taraf veriyor ve mesajı buraya dönüyor.
///
/// Kaydetmek grubu **yeniden kuruyor** (yayındaki bir grubun SSID'si ya da parolası
/// değiştirilemiyor), yani bağlı dizüstü düşüyor. Kullanıcı bunu basmadan önce okumalı.
class GroupSettingsSheet extends StatefulWidget {
  const GroupSettingsSheet({
    required this.settings,
    required this.bridge,
    required this.groupLive,
    super.key,
  });

  final GroupSettings settings;
  final NativeBridge bridge;

  /// Grup şu an ayakta mı — uyarı metni buna göre.
  final bool groupLive;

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

  String? _error;
  bool _saving = false;

  /// Kullanıcı yazmaya başlayınca reddedilme mesajı kalkıyor: düzeltilmiş bir alanın
  /// altında eski hatanın durması "hâlâ geçersiz" diye okunur.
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
    final scheme = Theme.of(context).colorScheme;
    return Padding(
      // Klavye açılınca form kaymasın.
      padding: EdgeInsets.fromLTRB(
        20,
        20,
        20,
        20 + MediaQuery.viewInsetsOf(context).bottom,
      ),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Text('Ağ ayarları', style: Theme.of(context).textTheme.titleLarge),
          const SizedBox(height: 20),
          TextField(
            controller: _name,
            onChanged: (_) => _clearError(),
            maxLength: widget.settings.maxNameLength,
            textCapitalization: TextCapitalization.none,
            autocorrect: false,
            decoration: InputDecoration(
              labelText: 'Ağ adı',
              // Önek değiştirilemiyor ve alanın solunda duruyor: kullanıcı
              // kaydedilemeyecek bir SSID yazamıyor, hata yolu hiç oluşmuyor.
              prefixText: widget.settings.prefix,
              border: const OutlineInputBorder(),
              helperText: 'Dizüstünde görünecek ağ adı',
            ),
          ),
          const SizedBox(height: 12),
          TextField(
            controller: _pass,
            onChanged: (_) => _clearError(),
            autocorrect: false,
            enableSuggestions: false,
            style: const TextStyle(fontFamily: 'monospace', letterSpacing: 1.2),
            decoration: InputDecoration(
              labelText: 'Parola',
              border: const OutlineInputBorder(),
              helperText:
                  'En az ${widget.settings.minPassphraseLength} karakter',
            ),
          ),
          if (_error != null) ...[
            const SizedBox(height: 12),
            Text(_error!, style: TextStyle(color: scheme.error)),
          ],
          const SizedBox(height: 16),
          Text(
            widget.groupLive
                ? 'Kaydedince grup yeni ad ve parolayla yeniden kurulur: '
                      'bağlı dizüstü düşer ve yeniden bağlanman gerekir.'
                : 'Yeni değerler bir sonraki başlatmada geçerli olur.',
            style: Theme.of(context).textTheme.bodySmall,
          ),
          const SizedBox(height: 20),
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
    );
  }
}
