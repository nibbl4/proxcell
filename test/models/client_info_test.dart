import 'package:flutter_test/flutter_test.dart';
import 'package:proxcell/core/models/client_info.dart';
import 'package:proxcell/core/models/engine_state.dart';

void main() {
  test('parses a peer row', () {
    final client = ClientInfo.fromMap({
      'ip': '192.168.49.10',
      'name': 'Work laptop',
      'bytesUp': 100,
      'bytesDown': 900,
      'connections': 3,
      'lastActive': 1765500000000,
      'connected': true,
      'blocked': false,
    })!;
    expect(client.label, 'Work laptop');
    expect(client.totalBytes, 1000);
    expect(client.connections, 3);
    expect(client.lastActive, isNotNull);
  });

  test('user name beats the device name, which beats the IP', () {
    final own = ClientInfo.fromMap({
      'ip': '1.2.3.4',
      'hostname': 'Taner-MacBook-Air',
    })!;
    expect(own.label, 'Taner-MacBook-Air');
    expect(own.hasName, isTrue);
    final renamed = ClientInfo.fromMap({
      'ip': '1.2.3.4',
      'hostname': 'Taner-MacBook-Air',
      'name': 'Work',
    })!;
    expect(renamed.label, 'Work');
  });

  test('label falls back to the IP and bad rows are dropped', () {
    final list = ClientInfo.listFrom([
      {'ip': '192.168.49.11'},
      {'name': 'no ip'},
      42,
    ]);
    expect(list, hasLength(1));
    expect(list.single.label, '192.168.49.11');
    expect(ClientInfo.listFrom(null), isEmpty);
  });

  test('EngineState carries clients and the device count', () {
    final state = EngineState.fromMap({
      'status': 'active',
      'clientCount': 2,
      'clients': [
        {'ip': '192.168.49.10'},
        {'ip': '192.168.49.11', 'blocked': true},
      ],
    });
    expect(state.isActive, isTrue);
    expect(state.clientCount, 2);
    expect(state.clients.last.blocked, isTrue);
    expect(EngineState.initial.clients, isEmpty);
  });
}
