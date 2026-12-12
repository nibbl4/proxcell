import 'package:flutter_test/flutter_test.dart';
import 'package:proxcell/core/models/wifi_qr.dart';

void main() {
  test('plain values are written as they are', () {
    expect(
      wifiQrPayload(ssid: 'DIRECT-px-Proxcell', passphrase: 'abcd2345'),
      'WIFI:T:WPA;S:DIRECT-px-Proxcell;P:abcd2345;;',
    );
  });

  test('field separators in the password are escaped', () {
    expect(
      wifiQrPayload(ssid: 'x', passphrase: r'a;b:c,d"e\f'),
      r'WIFI:T:WPA;S:x;P:a\;b\:c\,d\"e\\f;;',
    );
  });
}
