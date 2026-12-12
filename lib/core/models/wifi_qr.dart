/// The `WIFI:` text that phone cameras turn into "join this network".
library;

String wifiQrPayload({required String ssid, required String passphrase}) =>
    'WIFI:T:WPA;S:${_escape(ssid)};P:${_escape(passphrase)};;';

/// `\ ; , : "` separate or quote fields, so they are backslash escaped.
String _escape(String value) =>
    value.replaceAllMapped(RegExp(r'[\\;,:"]'), (m) => '\\${m[0]}');
