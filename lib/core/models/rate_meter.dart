/// Live transfer speed from the byte counters the heartbeat already carries.
///
/// Pure arithmetic: no timer, no platform call. The caller samples it once per `getState`.
library;

import 'engine_state.dart';

/// Bytes per second. `down` is towards the client device, `up` away from it.
class Rate {
  const Rate({this.up = 0, this.down = 0});

  static const zero = Rate();

  final double up;
  final double down;

  bool get isZero => up == 0 && down == 0;
}

class RateMeter {
  /// Weight of the newest sample; the rest is the previous value.
  static const double _smoothing = 0.6;

  /// Below this the smoothed value is only the tail of an earlier transfer.
  static const double _floor = 100;

  /// A longer gap means the heartbeat was paused: an average over it is not a live speed.
  static const Duration _maxGap = Duration(seconds: 10);

  final Map<String, _Sample> _samples = {};

  /// The total across all devices.
  Rate get total => _samples['']?.rate ?? Rate.zero;

  Rate of(String ip) => _samples[ip]?.rate ?? Rate.zero;

  /// [now] is any monotonic reading; only differences are used.
  void sample(EngineState state, Duration now) {
    final counters = <String, (int, int)>{
      '': (state.bytesUp, state.bytesDown),
      for (final c in state.clients) c.ip: (c.bytesUp, c.bytesDown),
    };
    _samples.removeWhere((key, _) => !counters.containsKey(key));
    counters.forEach((key, bytes) {
      final (up, down) = bytes;
      final last = _samples[key];
      var rate = Rate.zero;
      if (last != null) {
        final gap = now - last.at;
        // A counter going backwards means the proxy was rebuilt: start over.
        if (gap > Duration.zero &&
            gap <= _maxGap &&
            up >= last.up &&
            down >= last.down) {
          final seconds = gap.inMicroseconds / 1e6;
          rate = Rate(
            up: _smooth(last.rate.up, (up - last.up) / seconds),
            down: _smooth(last.rate.down, (down - last.down) / seconds),
          );
        }
      }
      _samples[key] = _Sample(up, down, now, rate);
    });
  }

  static double _smooth(double previous, double current) {
    final value = previous == 0
        ? current
        : current * _smoothing + previous * (1 - _smoothing);
    return value < _floor ? 0 : value;
  }
}

class _Sample {
  const _Sample(this.up, this.down, this.at, this.rate);

  final int up;
  final int down;
  final Duration at;
  final Rate rate;
}
