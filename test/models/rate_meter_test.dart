import 'package:flutter_test/flutter_test.dart';
import 'package:proxcell/core/models/engine_state.dart';
import 'package:proxcell/core/models/rate_meter.dart';

EngineState _state(int up, int down) =>
    EngineState.fromMap({'bytesUp': up, 'bytesDown': down});

void main() {
  const step = Duration(seconds: 2);

  test('the first sample has no speed', () {
    final meter = RateMeter()..sample(_state(1000, 5000), Duration.zero);
    expect(meter.total.isZero, isTrue);
  });

  test('speed is the difference over time, then smoothed', () {
    final meter = RateMeter()
      ..sample(_state(0, 0), Duration.zero)
      ..sample(_state(2000, 20000), step);
    expect(meter.total.up, 1000);
    expect(meter.total.down, 10000);

    meter.sample(_state(2000, 20000), step * 2);
    expect(meter.total.down, closeTo(4000, 0.001));
  });

  test('a counter going backwards or a long pause starts over', () {
    final meter = RateMeter()
      ..sample(_state(5000, 5000), Duration.zero)
      ..sample(_state(10, 10), step);
    expect(meter.total.isZero, isTrue);

    meter.sample(_state(90000, 90000), const Duration(minutes: 1));
    expect(meter.total.isZero, isTrue);
  });
}
