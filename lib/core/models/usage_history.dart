/// Per-day data history, as kept by `UsageStore` / `UsageBuckets` on the Kotlin side.
library;

/// Bytes carried on one local calendar day.
class DayUsage {
  const DayUsage({required this.day, required this.up, required this.down});

  /// Local midnight of the day.
  final DateTime day;
  final int up;
  final int down;

  int get total => up + down;
}

/// Bytes carried in one calendar month — derived from the days, never stored.
class MonthUsage {
  const MonthUsage({
    required this.year,
    required this.month,
    required this.up,
    required this.down,
  });

  final int year;
  final int month;
  final int up;
  final int down;

  int get total => up + down;
}

class UsageHistory {
  const UsageHistory(this.days);

  static const empty = UsageHistory([]);

  /// Oldest first, only days that carried data.
  final List<DayUsage> days;

  bool get isEmpty => days.isEmpty;

  /// Parses `[{day: "2026-12-12", up, down}]`; entries that do not parse are skipped.
  factory UsageHistory.fromList(List<Object?>? raw) {
    final days = <DayUsage>[];
    for (final entry in raw ?? const <Object?>[]) {
      if (entry is! Map) continue;
      final day = DateTime.tryParse('${entry['day']}');
      if (day == null) continue;
      days.add(
        DayUsage(
          day: DateTime(day.year, day.month, day.day),
          up: (entry['up'] as num?)?.toInt() ?? 0,
          down: (entry['down'] as num?)?.toInt() ?? 0,
        ),
      );
    }
    days.sort((a, b) => a.day.compareTo(b.day));
    return UsageHistory(days);
  }

  DayUsage dayOf(DateTime when) {
    final key = DateTime(when.year, when.month, when.day);
    for (final d in days.reversed) {
      if (d.day == key) return d;
      if (d.day.isBefore(key)) break;
    }
    return DayUsage(day: key, up: 0, down: 0);
  }

  /// The last [count] days ending with [today], **with the empty days filled in** — a chart
  /// with gaps closed up would make a quiet week look like a busy one.
  List<DayUsage> lastDays(int count, DateTime today) {
    final end = DateTime(today.year, today.month, today.day);
    return [
      for (var i = count - 1; i >= 0; i--)
        dayOf(DateTime(end.year, end.month, end.day - i)),
    ];
  }

  /// Newest first.
  List<MonthUsage> get months {
    final totals = <int, List<int>>{};
    for (final d in days) {
      final key = d.day.year * 12 + (d.day.month - 1);
      final t = totals.putIfAbsent(key, () => [0, 0]);
      t[0] += d.up;
      t[1] += d.down;
    }
    final keys = totals.keys.toList()..sort((a, b) => b.compareTo(a));
    return [
      for (final k in keys)
        MonthUsage(
          year: k ~/ 12,
          month: k % 12 + 1,
          up: totals[k]![0],
          down: totals[k]![1],
        ),
    ];
  }

  MonthUsage monthOf(DateTime when) {
    for (final m in months) {
      if (m.year == when.year && m.month == when.month) return m;
    }
    return MonthUsage(year: when.year, month: when.month, up: 0, down: 0);
  }
}
