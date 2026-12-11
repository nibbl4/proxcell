import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../core/bridge/native_bridge.dart';
import '../../core/models/usage_history.dart';
import '../../shared/format.dart';

/// Data used per day and per month.
///
/// Pulled from the engine when the tab becomes visible ([visible] turning true) — the history
/// changes at most once a minute on disk, so polling it would only spend bridge calls (§7,
/// "sparse UI updates"). The numbers use the same base-1000 scale as the rest of the app.
class UsageScreen extends StatefulWidget {
  const UsageScreen({super.key, required this.visible});

  final bool visible;

  @override
  State<UsageScreen> createState() => _UsageScreenState();
}

class _UsageScreenState extends State<UsageScreen> {
  final NativeBridge _bridge = NativeBridge();

  UsageHistory? _history;

  /// The bar the user tapped; null shows today.
  int? _selected;

  static const _chartDays = 30;

  @override
  void initState() {
    super.initState();
    if (widget.visible) _load();
  }

  @override
  void didUpdateWidget(UsageScreen old) {
    super.didUpdateWidget(old);
    if (widget.visible && !old.visible) _load();
  }

  Future<void> _load() async {
    try {
      final history = await _bridge.usageHistory();
      if (mounted) setState(() => _history = history);
    } on PlatformException {
      if (mounted) setState(() => _history ??= UsageHistory.empty);
    }
  }

  Future<void> _clear() async {
    final ok = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('Clear the history'),
        content: const Text(
          'Daily and monthly figures are deleted. The total counter on the main screen is kept.',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context, false),
            child: const Text('Cancel'),
          ),
          TextButton(
            onPressed: () => Navigator.pop(context, true),
            child: const Text('Clear'),
          ),
        ],
      ),
    );
    if (ok != true) return;
    try {
      final history = await _bridge.clearUsageHistory();
      if (mounted) {
        setState(() {
          _history = history;
          _selected = null;
        });
      }
    } on PlatformException catch (e) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(content: Text('Could not clear: ${e.message}')),
        );
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final history = _history;
    return Scaffold(
      appBar: AppBar(
        title: const Text('Usage'),
        actions: [
          if (history != null && !history.isEmpty)
            PopupMenuButton<void>(
              tooltip: 'More',
              itemBuilder: (_) => [
                PopupMenuItem(
                  onTap: _clear,
                  child: const Text('Clear history'),
                ),
              ],
            ),
        ],
      ),
      body: SafeArea(
        child: history == null
            ? const Center(child: CircularProgressIndicator())
            : RefreshIndicator(onRefresh: _load, child: _body(history)),
      ),
    );
  }

  Widget _body(UsageHistory history) {
    final theme = Theme.of(context);
    final now = DateTime.now();
    if (history.isEmpty) {
      return ListView(
        padding: const EdgeInsets.all(32),
        children: [
          const SizedBox(height: 80),
          Icon(
            Icons.bar_chart_rounded,
            size: 40,
            color: theme.colorScheme.onSurfaceVariant,
          ),
          const SizedBox(height: 12),
          Text(
            'Nothing used yet',
            textAlign: TextAlign.center,
            style: theme.textTheme.titleMedium,
          ),
        ],
      );
    }

    final days = history.lastDays(_chartDays, now);
    final shown = days[_selected ?? days.length - 1];
    final month = history.monthOf(now);
    final months = history.months;

    return ListView(
      padding: const EdgeInsets.fromLTRB(20, 8, 20, 24),
      children: [
        Row(
          children: [
            _Stat(
              label: _selected == null ? 'Today' : _dayLabel(shown.day),
              value: formatBytes(shown.total),
            ),
            _Stat(label: 'This month', value: formatBytes(month.total)),
          ],
        ),
        const SizedBox(height: 20),
        Card(
          child: Padding(
            padding: const EdgeInsets.fromLTRB(16, 16, 16, 12),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Text('Last 30 days', style: theme.textTheme.labelMedium),
                const SizedBox(height: 12),
                SizedBox(
                  height: 140,
                  child: _DayBars(
                    days: days,
                    selected: _selected ?? days.length - 1,
                    onSelect: (i) => setState(
                      () => _selected = i == days.length - 1 ? null : i,
                    ),
                  ),
                ),
                const SizedBox(height: 6),
                Row(
                  mainAxisAlignment: MainAxisAlignment.spaceBetween,
                  children: [
                    Text(
                      _dayLabel(days.first.day),
                      style: theme.textTheme.bodySmall,
                    ),
                    Text('Today', style: theme.textTheme.bodySmall),
                  ],
                ),
              ],
            ),
          ),
        ),
        const SizedBox(height: 20),
        Padding(
          padding: const EdgeInsets.only(left: 4, bottom: 4),
          child: Text('By month', style: theme.textTheme.labelMedium),
        ),
        for (final m in months)
          ListTile(
            contentPadding: const EdgeInsets.symmetric(horizontal: 4),
            title: Text('${_monthNames[m.month - 1]} ${m.year}'),
            subtitle: Text(
              '↑ ${formatBytes(m.up)}   ↓ ${formatBytes(m.down)}',
              style: theme.textTheme.bodySmall,
            ),
            trailing: Text(
              formatBytes(m.total),
              style: theme.textTheme.titleMedium,
            ),
          ),
      ],
    );
  }

  static String _dayLabel(DateTime d) => '${d.day} ${_monthNames[d.month - 1]}';
}

const _monthNames = [
  'Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', //
  'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec',
];

class _Stat extends StatelessWidget {
  const _Stat({required this.label, required this.value});

  final String label;
  final String value;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Expanded(
      child: Padding(
        padding: const EdgeInsets.only(left: 4),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(label, style: theme.textTheme.labelMedium),
            const SizedBox(height: 2),
            Text(value, style: theme.textTheme.headlineSmall),
          ],
        ),
      ),
    );
  }
}

/// Thirty bars, one per day, tap to read a day. Drawn by hand: one chart does not justify a
/// charting package (the Flutter side has zero dependencies).
class _DayBars extends StatelessWidget {
  const _DayBars({
    required this.days,
    required this.selected,
    required this.onSelect,
  });

  final List<DayUsage> days;
  final int selected;
  final ValueChanged<int> onSelect;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return LayoutBuilder(
      builder: (context, constraints) {
        void pick(Offset at) {
          final i = (at.dx / constraints.maxWidth * days.length).floor();
          onSelect(i.clamp(0, days.length - 1));
        }

        return GestureDetector(
          behavior: HitTestBehavior.opaque,
          onTapDown: (d) => pick(d.localPosition),
          onHorizontalDragUpdate: (d) => pick(d.localPosition),
          child: CustomPaint(
            size: Size(constraints.maxWidth, constraints.maxHeight),
            painter: _BarsPainter(
              values: [for (final d in days) d.total],
              selected: selected,
              bar: scheme.primary.withValues(alpha: 0.35),
              highlight: scheme.primary,
              baseline: scheme.outlineVariant,
            ),
          ),
        );
      },
    );
  }
}

class _BarsPainter extends CustomPainter {
  _BarsPainter({
    required this.values,
    required this.selected,
    required this.bar,
    required this.highlight,
    required this.baseline,
  });

  final List<int> values;
  final int selected;
  final Color bar;
  final Color highlight;
  final Color baseline;

  @override
  void paint(Canvas canvas, Size size) {
    final peak = values.fold<int>(0, (a, b) => a > b ? a : b);
    final slot = size.width / values.length;
    final width = slot * 0.62;
    final paint = Paint();
    for (var i = 0; i < values.length; i++) {
      final v = values[i];
      // A day with any traffic gets at least a sliver, so "a little" never reads as "none".
      final h = peak == 0 || v == 0
          ? 0.0
          : (v / peak * (size.height - 2)).clamp(3.0, size.height);
      if (h == 0) continue;
      paint.color = i == selected ? highlight : bar;
      final left = i * slot + (slot - width) / 2;
      canvas.drawRRect(
        RRect.fromRectAndRadius(
          Rect.fromLTWH(left, size.height - h, width, h),
          const Radius.circular(3),
        ),
        paint,
      );
    }
    canvas.drawLine(
      Offset(0, size.height),
      Offset(size.width, size.height),
      Paint()
        ..color = baseline
        ..strokeWidth = 1,
    );
  }

  @override
  bool shouldRepaint(_BarsPainter old) =>
      old.selected != selected ||
      old.bar != bar ||
      old.highlight != highlight ||
      !_sameValues(old.values, values);

  static bool _sameValues(List<int> a, List<int> b) {
    if (a.length != b.length) return false;
    for (var i = 0; i < a.length; i++) {
      if (a[i] != b[i]) return false;
    }
    return true;
  }
}
