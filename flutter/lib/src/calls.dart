part of '../noctule.dart';

final class _Call {
  _Call(this.onValue);

  final void Function(Object? value) onValue;
  final result = Completer<Object?>();
}

/// Numbers the calls to the Android side and hands out its answers.
final class _Calls {
  _Calls() {
    _channel.setMethodCallHandler(_onEvent);
  }

  static const _channel = MethodChannel('noctule');

  final _running = <int, _Call>{};

  // Random, because Android may still be ending calls from before a hot restart.
  int _lastId = Random().nextInt(1 << 30);

  (int, Future<Object?>) start(String method, Map<String, Object?> arguments,
      void Function(Object?) onValue) {
    final id = ++_lastId;
    final call = _running[id] = _Call(onValue);
    _invoke<void>('start', {'id': id, 'method': method, 'arguments': arguments})
        .catchError((Object error) {
      _running.remove(id)?.result.completeError(error);
    });
    return (id, call.result.future);
  }

  /// No more values are reported for [id].
  Future<void> cancel(int id) =>
      _running.remove(id) == null ? Future.value() : _invoke('cancel', id);

  Future<bool> requestMicrophone() async =>
      await _invoke<bool>('requestMicrophone') ?? false;

  Future<T?> _invoke<T>(String method, [Object? arguments]) async {
    try {
      return await _channel.invokeMethod<T>(method, arguments);
    } on MissingPluginException {
      throw const NoctuleException(NoctuleErrorCode.unsupported,
          'Noctule works only on Android phones.');
    }
  }

  Future<void> _onEvent(MethodCall message) async {
    final event = message.arguments as _Json;
    final id = event['id']! as int;
    final value = event['value'];
    switch (event['type']) {
      case 'value':
        _running[id]?.onValue(value);
      case 'done':
        _running.remove(id)?.result.complete(value);
      case 'error':
        _running.remove(id)?.result.completeError(_exception(value)!);
    }
  }
}
