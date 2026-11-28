import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'screen_config.dart';

typedef CreateRfSessionClient =
    RfSessionClient Function(Uri base, String username, String password);

abstract interface class RfSessionClient {
  Future<RfSessionView> start();
  Future<RfSessionView> confirmReplacement(RfSessionView session);
  Future<RfSessionView> selectMenuItem(RfSessionView session, int choice);
  Future<RfSessionView> submitPutawayEntry(RfSessionView session, String value);
  Future<void> close(RfSessionView session);
  void dispose();
}

class RfSessionView {
  const RfSessionView({
    required this.id,
    required this.mode,
    required this.revision,
    required this.title,
    required this.menuItems,
    this.dialog,
    this.configuration,
    this.putawayStep,
    this.details = const [],
    this.notice,
  });

  final String id;
  final String mode;
  final int revision;
  final String title;
  final List<RfMenuItem> menuItems;
  final RfStartupDialog? dialog;
  final ScreenConfig? configuration;
  final RfPutawayStep? putawayStep;
  final List<RfDetail> details;
  final String? notice;

  factory RfSessionView.fromJson(Object? payload) {
    final envelope = _object(payload);
    final session = _object(envelope['session']);
    final screen = _object(envelope['screen']);
    final id = _text(session['sessionId']);
    final mode = _text(session['mode']);
    final status = session['status'];
    final revision = session['screenRevision'];
    if (!_sessionIdPattern.hasMatch(id) ||
        revision is! int ||
        revision < 1 ||
        screen['screenRevision'] != revision ||
        (mode != 'MOCK' && mode != 'ORACLE_TEST')) {
      throw const FormatException('Invalid RF session metadata.');
    }
    final items = screen['menuItems'];
    if (items is! List) {
      throw const FormatException('Invalid RF menu.');
    }
    RfStartupDialog? dialog;
    ScreenConfig? configuration;
    if (screen['responseType'] == 'DIALOG' &&
        status == 'AWAITING_DIALOG_RESPONSE') {
      final details = _object(screen['dialog']);
      final canRespond = details['canRespond'];
      if (canRespond is! bool) {
        throw const FormatException('Invalid RF startup prompt.');
      }
      dialog = RfStartupDialog(
        message: _text(details['message']),
        canReplace:
            canRespond && details['type'] == 'yesno' && mode == 'ORACLE_TEST',
      );
    } else if (screen['responseType'] == 'SCREEN' && status == 'ACTIVE') {
      configuration = ScreenConfig.fromResponse(screen);
    } else if (screen['responseType'] != 'MENU' || status != 'ACTIVE') {
      throw const FormatException('Unsupported RF screen.');
    }
    final step = switch (screen['putawayStep']) {
      null => null,
      'LPN' => RfPutawayStep.lpn,
      'LOCATION' => RfPutawayStep.location,
      _ => throw const FormatException('Invalid putaway step.'),
    };
    final details = screen['details'] ?? const [];
    final notice = screen['notice'];
    if (details is! List || (step != null && configuration == null)) {
      throw const FormatException('Invalid putaway screen details.');
    }
    return RfSessionView(
      id: id,
      mode: mode,
      revision: revision,
      title: _text(screen['title']),
      menuItems: List.unmodifiable(
        items.map((item) => RfMenuItem.fromJson(_object(item))),
      ),
      dialog: dialog,
      configuration: configuration,
      putawayStep: step,
      details: List.unmodifiable(
        details.map((detail) => RfDetail.fromJson(_object(detail))),
      ),
      notice: notice == null ? null : _text(notice),
    );
  }
}

enum RfPutawayStep { lpn, location }

class RfDetail {
  const RfDetail(this.label, this.value);

  final String label;
  final String value;

  factory RfDetail.fromJson(Map<String, dynamic> detail) {
    final value = detail['value'];
    if (value is! String)
      throw const FormatException('Invalid putaway detail.');
    return RfDetail(_text(detail['label']), value);
  }
}

class RfMenuItem {
  const RfMenuItem(this.label, this.choice);

  final String label;
  final int? choice;

  factory RfMenuItem.fromJson(Map<String, dynamic> item) {
    final choice = item['choice'];
    if (choice != null && (choice is! int || choice < 1)) {
      throw const FormatException('Invalid RF menu choice.');
    }
    return RfMenuItem(_text(item['label']), choice as int?);
  }
}

class RfStartupDialog {
  const RfStartupDialog({required this.message, required this.canReplace});

  final String message;
  final bool canReplace;
}

class RfSessionFailure implements Exception {
  const RfSessionFailure(this.message, {this.blocksNavigation = false});

  final String message;
  final bool blocksNavigation;
}

class RfSessionApi implements RfSessionClient {
  RfSessionApi(this._base, String username, String password)
    : _authorization =
          'Basic ${base64Encode(utf8.encode('$username:$password'))}';

  static const _timeout = Duration(seconds: 20);
  final Uri _base;
  HttpClient _client = _newClient();
  String? _authorization;
  Cookie? _sessionCookie;

  static HttpClient _newClient() =>
      HttpClient()..connectionTimeout = const Duration(seconds: 5);

  @override
  Future<RfSessionView> start() =>
      _writeSession('/sessions', {'connectionId': 1}, HttpStatus.created);

  @override
  Future<RfSessionView> confirmReplacement(RfSessionView session) async {
    if (!(session.dialog?.canReplace ?? false)) {
      throw const RfSessionFailure(
        'This screen has no replacement prompt to confirm.',
      );
    }
    return _transition(session, 'confirm-replacement', {'decision': 'YES'});
  }

  @override
  Future<RfSessionView> selectMenuItem(
    RfSessionView session,
    int choice,
  ) async {
    if (!session.menuItems.any((item) => item.choice == choice)) {
      throw const RfSessionFailure('This menu choice is unavailable.');
    }
    return _transition(session, 'menu-choice', {'choice': choice});
  }

  @override
  Future<RfSessionView> submitPutawayEntry(
    RfSessionView session,
    String value,
  ) {
    if (session.putawayStep == null) {
      throw const RfSessionFailure('This screen has no putaway input.');
    }
    return _transition(session, 'putaway-entry', {'value': value});
  }

  Future<RfSessionView> _transition(
    RfSessionView session,
    String action,
    Map<String, Object> payload,
  ) async {
    final updated = await _writeSession('${_sessionPath(session)}/$action', {
      'screenRevision': session.revision,
      ...payload,
    }, HttpStatus.ok);
    if (updated.id != session.id ||
        updated.mode != session.mode ||
        updated.revision != session.revision + 1) {
      throw _unclearScreen;
    }
    return updated;
  }

  @override
  Future<void> close(RfSessionView session) async {
    final token = await _csrf();
    final result = await _request(
      'DELETE',
      _sessionPath(session),
      csrfToken: token,
    );
    if (result.status == HttpStatus.noContent) return;
    if (result.status == HttpStatus.notFound &&
        _problemCode(result.body) == 'SESSION_NOT_FOUND') {
      return;
    }
    throw _failure(result, changesOracle: false);
  }

  Future<RfSessionView> _writeSession(
    String path,
    Map<String, Object> payload,
    int expectedStatus,
  ) async {
    final token = await _csrf();
    final response = await _request(
      'POST',
      path,
      csrfToken: token,
      payload: payload,
    );
    if (response.status != expectedStatus) {
      throw _failure(response, changesOracle: true);
    }
    try {
      return RfSessionView.fromJson(jsonDecode(response.body));
    } on FormatException {
      throw _unclearScreen;
    }
  }

  Future<String> _csrf() async {
    final response = await _request('GET', '/csrf');
    if (response.status != HttpStatus.ok) {
      throw _failure(response, changesOracle: false);
    }
    try {
      final payload = _object(jsonDecode(response.body));
      final header = _text(payload['headerName']);
      final token = _text(payload['token']);
      if (header.toLowerCase() != 'x-csrf-token' ||
          !RegExp(r'^[A-Za-z0-9_=-]{1,512}$').hasMatch(token) ||
          _sessionCookie == null) {
        throw const FormatException('Invalid CSRF response.');
      }
      return token;
    } on FormatException {
      throw const RfSessionFailure(
        'The backend did not establish a protected session.',
      );
    }
  }

  Future<_RfResponse> _request(
    String method,
    String path, {
    String? csrfToken,
    Map<String, Object>? payload,
  }) async {
    final authorization = _authorization;
    if (authorization == null) {
      throw const RfSessionFailure('The backend connection was closed.');
    }
    final client = _client;
    try {
      return await _exchange(
        client,
        authorization,
        method,
        path,
        csrfToken,
        payload,
      ).timeout(_timeout);
    } on TimeoutException {
      client.close(force: true);
      if (_authorization != null) _client = _newClient();
      throw _transportFailure(method);
    } on IOException {
      throw _transportFailure(method);
    }
  }

  Future<_RfResponse> _exchange(
    HttpClient client,
    String authorization,
    String method,
    String path,
    String? csrfToken,
    Map<String, Object>? payload,
  ) async {
    final prefix = _base.path.replaceFirst(RegExp(r'/+$'), '');
    final url = _base.replace(path: '$prefix/api/v1/rf$path');
    final request = await client.openUrl(method, url);
    request.followRedirects = false;
    request.headers.set(HttpHeaders.authorizationHeader, authorization);
    request.headers.set(
      HttpHeaders.acceptHeader,
      'application/json, application/problem+json',
    );
    if (_sessionCookie case final cookie?) request.cookies.add(cookie);
    if (csrfToken != null) request.headers.set('X-CSRF-TOKEN', csrfToken);
    if (payload != null) {
      request.headers.contentType = ContentType.json;
      request.write(jsonEncode(payload));
    }

    final response = await request.close();
    if (_authorization != null) {
      for (final cookie in response.cookies) {
        if (cookie.name == 'JSESSIONID' &&
            (!cookie.secure || _base.scheme == 'https')) {
          _sessionCookie = cookie.value.isEmpty || cookie.maxAge == 0
              ? null
              : cookie;
        }
      }
    }
    final bytes = <int>[];
    await for (final chunk in response) {
      if (bytes.length + chunk.length > 64 * 1024) {
        throw _transportFailure(method);
      }
      bytes.addAll(chunk);
    }
    return _RfResponse(
      response.statusCode,
      utf8.decode(bytes, allowMalformed: true),
    );
  }

  String _sessionPath(RfSessionView session) {
    if (!_sessionIdPattern.hasMatch(session.id)) {
      throw const RfSessionFailure('The application session ID is invalid.');
    }
    return '/sessions/${session.id}';
  }

  @override
  void dispose() {
    _authorization = null;
    _sessionCookie = null;
    _client.close(force: true);
  }
}

final _sessionIdPattern = RegExp(
  r'^[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}$',
);

class _RfResponse {
  const _RfResponse(this.status, this.body);

  final int status;
  final String body;
}

Map<String, dynamic> _object(Object? value) {
  if (value is Map<String, dynamic>) return value;
  throw const FormatException('Expected an RF response object.');
}

String _text(Object? value) {
  if (value is String && value.trim().isNotEmpty) return value;
  throw const FormatException('An RF response field is missing.');
}

String? _problemCode(String body) {
  try {
    final code = _object(jsonDecode(body))['code'];
    return code is String ? code : null;
  } on FormatException {
    return null;
  }
}

RfSessionFailure _transportFailure(String method) => method == 'POST'
    ? const RfSessionFailure(
        'The request may have reached TEST3. Check the Oracle session before trying again.',
        blocksNavigation: true,
      )
    : const RfSessionFailure('Could not complete the request to the backend.');

RfSessionFailure _failure(_RfResponse response, {required bool changesOracle}) {
  return switch (_problemCode(response.body)) {
    'ORACLE_OUTCOME_UNKNOWN' ||
    'ORACLE_RECOVERY_REQUIRED' => _transportFailure('POST'),
    'ORACLE_START_IN_PROGRESS' ||
    'ORACLE_REQUEST_IN_PROGRESS' => const RfSessionFailure(
      'Another Oracle RF request is already in progress.',
    ),
    'ORACLE_SESSION_ALREADY_OPEN' => const RfSessionFailure(
      'An application RF session is already open for this login.',
    ),
    'ORACLE_AUTH_REJECTED' => const RfSessionFailure(
      'Oracle TEST3 rejected the backend’s configured login.',
    ),
    'CONNECTION_NOT_FOUND' => const RfSessionFailure(
      'This application login cannot use the RF connection.',
    ),
    'SESSION_EXPIRED' || 'SESSION_NOT_FOUND' => const RfSessionFailure(
      'This application RF session is no longer available.',
    ),
    'STALE_SCREEN' => const RfSessionFailure(
      'The RF screen has changed. Close the app session to continue.',
      blocksNavigation: true,
    ),
    'ORACLE_CONFIRMATION_UNAVAILABLE' => const RfSessionFailure(
      'The startup prompt is no longer available for confirmation.',
    ),
    'MENU_CHOICE_UNAVAILABLE' => const RfSessionFailure(
      'This menu choice is unavailable.',
    ),
    'PUTAWAY_ENTRY_UNAVAILABLE' => const RfSessionFailure(
      'This screen has no available putaway input.',
      blocksNavigation: true,
    ),
    'INVALID_PUTAWAY_VALUE' || 'INVALID_REQUEST' => const RfSessionFailure(
      'Enter a valid value for this field.',
    ),
    'SCREEN_CONFIGURATION_NOT_FOUND' => const RfSessionFailure(
      'The backend needs the saved configuration for this screen.',
    ),
    _ when response.status == 401 || response.status == 403 =>
      const RfSessionFailure(
        'Access denied. Check your backend login and RF settings.',
      ),
    _ when response.status == 404 => const RfSessionFailure(
      'RF sessions are unavailable on this backend.',
    ),
    _ when changesOracle && response.status >= 500 => _transportFailure('POST'),
    _ => RfSessionFailure('The backend returned HTTP ${response.status}.'),
  };
}

const _unclearScreen = RfSessionFailure(
  'The session result is unclear. Check the Oracle TEST session before trying again.',
  blocksNavigation: true,
);
