/// On-screen byte formatting.
library;

/// Human-readable bytes. The base-1000 scale is **deliberate**: it is the one carriers
/// and operating systems use for data quotas (1 GB = 10⁹), whereas base 1024 is the
/// convention of the memory world. "How much data have I burned" must be read on the
/// carrier's scale.
String formatBytes(int bytes) {
  if (bytes < 1000) return '$bytes B';
  const units = ['kB', 'MB', 'GB', 'TB'];
  var value = bytes / 1000;
  var unit = 0;
  while (value >= 1000 && unit < units.length - 1) {
    value /= 1000;
    unit++;
  }
  // One decimal below 10: 1.4 MB is readable, 847.3 MB is noise.
  final digits = value < 10 ? 1 : 0;
  return '${value.toStringAsFixed(digits)} ${units[unit]}';
}

String formatRate(double bytesPerSecond) =>
    '${formatBytes(bytesPerSecond.round())}/s';
