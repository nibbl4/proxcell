import 'package:flutter_test/flutter_test.dart';
import 'package:proxcell/shared/format.dart';

void main() {
  test('base-1000 units, one decimal below ten', () {
    expect(formatBytes(0), '0 B');
    expect(formatBytes(999), '999 B');
    expect(formatBytes(1000), '1.0 kB');
    expect(formatBytes(1450000), '1.4 MB');
    expect(formatBytes(148000000), '148 MB');
    expect(formatBytes(2500000000), '2.5 GB');
  });
}
