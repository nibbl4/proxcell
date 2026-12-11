import 'package:flutter_test/flutter_test.dart';
import 'package:proxcell/core/models/usage_history.dart';

void main() {
  final history = UsageHistory.fromList([
    {'day': '2026-12-12', 'up': 10, 'down': 90},
    {'day': '2026-11-30', 'up': 1, 'down': 2},
    {'day': '2026-12-01', 'up': 5, 'down': 5},
    {'day': 'junk', 'up': 1, 'down': 1},
    'not a map',
  ]);

  test('parses, sorts and skips junk', () {
    expect(history.days.map((d) => d.day), [
      DateTime(2026, 11, 30),
      DateTime(2026, 12, 1),
      DateTime(2026, 12, 12),
    ]);
  });

  test('months are summed from days, newest first', () {
    final months = history.months;
    expect(months.map((m) => '${m.year}-${m.month}'), ['2026-12', '2026-11']);
    expect(months.first.total, 110);
    expect(history.monthOf(DateTime(2026, 12, 20)).up, 15);
    expect(history.monthOf(DateTime(2025, 1, 1)).total, 0);
  });

  test('lastDays fills empty days', () {
    final days = history.lastDays(3, DateTime(2026, 12, 13, 18));
    expect(days.map((d) => d.day), [
      DateTime(2026, 12, 11),
      DateTime(2026, 12, 12),
      DateTime(2026, 12, 13),
    ]);
    expect(days.map((d) => d.total), [0, 100, 0]);
  });

  test('null and empty input give an empty history', () {
    expect(UsageHistory.fromList(null).isEmpty, isTrue);
    expect(UsageHistory.empty.months, isEmpty);
  });
}
