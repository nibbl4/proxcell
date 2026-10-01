/// Ekranda bayt gösterimi.
library;

/// İnsan okunur bayt. 1000 tabanı **bilinçli**: operatörlerin ve işletim sistemlerinin
/// veri kotasında kullandığı taban bu (1 GB = 10⁹), oysa 1024 tabanı bellek tarafının
/// geleneği. "Ne kadar veri yaktım" sorusunun cevabı operatörün ölçeğiyle okunmalı.
String formatBytes(int bytes) {
  if (bytes < 1000) return '$bytes B';
  const units = ['kB', 'MB', 'GB', 'TB'];
  var value = bytes / 1000;
  var unit = 0;
  while (value >= 1000 && unit < units.length - 1) {
    value /= 1000;
    unit++;
  }
  // 10'un altında tek ondalık: 1.4 MB okunur, 847.3 MB gürültü.
  final digits = value < 10 ? 1 : 0;
  return '${value.toStringAsFixed(digits)} ${units[unit]}';
}
