import 'dart:convert';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:wms_renderer/main.dart';
import 'package:wms_renderer/rf_session_api.dart';

const _sessionId = '00000000-0000-4000-8000-000000000001';
const _warning =
    'Another active session exists. That session will end. Proceed?';

Map<String, Object> _envelope({
  required bool pending,
  bool canRespond = true,
}) => {
  'session': {
    'sessionId': _sessionId,
    'mode': 'ORACLE_TEST',
    'status': pending ? 'AWAITING_DIALOG_RESPONSE' : 'ACTIVE',
    'screenRevision': pending ? 1 : 2,
  },
  'screen': {
    'responseType': pending ? 'DIALOG' : 'MENU',
    'screenRevision': pending ? 1 : 2,
    'title': pending ? 'Oracle RF startup' : 'Oracle RF menu',
    'menuItems': pending
        ? []
        : [
            {'label': 'Inbound', 'choice': 2},
          ],
    'dialog': pending
        ? {'type': 'yesno', 'message': _warning, 'canRespond': canRespond}
        : null,
  },
};

Map<String, Object> _navigationEnvelope(int revision) => {
  'session': {
    'sessionId': _sessionId,
    'mode': 'ORACLE_TEST',
    'status': 'ACTIVE',
    'screenRevision': revision,
  },
  'screen': {
    'responseType': revision == 3 ? 'MENU' : 'SCREEN',
    'screenRevision': revision,
    'title': revision == 3 ? 'Inbound' : 'User Directed Putaway',
    'menuItems': revision == 3
        ? [
            {'label': 'Another Inbound Screen'},
            {'label': 'User Directed Putaway', 'choice': 4},
          ]
        : [],
    if (revision == 4) 'putawayStep': 'LPN',
    if (revision == 4)
      'configuration': {
        'type': 'Page',
        'properties': {'title': 'User Directed Putaway'},
        'children': [
          {
            'type': 'TextInput',
            'properties': {
              'id': 'textLPN',
              'label': 'LPN:',
              '_required': true,
              '_alterCase': 'Uppercase',
            },
          },
        ],
      },
  },
};

Map<String, Object> _submittedEnvelope(int revision) {
  final location = revision == 5;
  return {
    'session': {
      'sessionId': _sessionId,
      'mode': 'ORACLE_TEST',
      'status': 'ACTIVE',
      'screenRevision': revision,
    },
    'screen': {
      'responseType': 'SCREEN',
      'screenRevision': revision,
      'title': 'User Directed Putaway',
      'menuItems': [],
      'putawayStep': location ? 'LOCATION' : 'LPN',
      if (location)
        'details': [
          {'label': 'LPN:', 'value': 'TEST-LPN'},
          {'label': 'Curr locn:', 'value': 'TEST-STAGING'},
        ],
      if (!location) 'notice': 'Oracle returned to LPN entry.',
      'configuration': {
        'type': 'Page',
        'properties': {'title': 'User Directed Putaway'},
        'children': [
          {
            'type': 'TextInput',
            'properties': {
              'id': location ? 'location' : 'textLPN',
              'label': location ? 'Locn:' : 'LPN:',
              '_required': true,
              '_alterCase': 'Uppercase',
            },
          },
        ],
      },
    },
  };
}

class _LoopbackHttpOverrides extends HttpOverrides {
  @override
  HttpClient createHttpClient(SecurityContext? context) =>
      super.createHttpClient(context)..findProxy = (_) => 'DIRECT';
}

class _FixtureClient implements RfSessionClient {
  _FixtureClient({this.canRespond = true, this.unknownConfirmation = false});

  final bool canRespond;
  final bool unknownConfirmation;
  int starts = 0;
  final confirmed = <int>[];
  final selected = <(int, int)>[];
  final submitted = <(int, String)>[];
  final closed = <int>[];

  @override
  Future<RfSessionView> start() async {
    starts++;
    return RfSessionView.fromJson(
      _envelope(pending: true, canRespond: canRespond),
    );
  }

  @override
  Future<RfSessionView> confirmReplacement(RfSessionView session) async {
    confirmed.add(session.revision);
    if (unknownConfirmation) {
      throw const RfSessionFailure('Confirmation outcome is unknown.');
    }
    return RfSessionView.fromJson(_envelope(pending: false));
  }

  @override
  Future<void> close(RfSessionView session) async =>
      closed.add(session.revision);

  @override
  Future<RfSessionView> selectMenuItem(
    RfSessionView session,
    int choice,
  ) async {
    selected.add((session.revision, choice));
    return RfSessionView.fromJson(_navigationEnvelope(session.revision + 1));
  }

  @override
  Future<RfSessionView> submitPutawayEntry(
    RfSessionView session,
    String value,
  ) async {
    submitted.add((session.revision, value));
    return RfSessionView.fromJson(_submittedEnvelope(session.revision + 1));
  }

  @override
  void dispose() {}
}

Future<void> _openFromConnection(
  WidgetTester tester,
  _FixtureClient client,
) async {
  await tester.pumpWidget(
    WmsRendererApp(
      createRfClient: (base, username, password) {
        expect(base, Uri.parse('https://warehouse.example'));
        expect(username, 'user');
        expect(password, 'fixture-password');
        return client;
      },
    ),
  );
  final fields = find.byType(TextFormField);
  await tester.enterText(fields.at(0), 'https://warehouse.example');
  await tester.enterText(fields.at(1), '');
  await tester.enterText(fields.at(3), 'fixture-password');
  final start = find.text('Start RF session');
  await tester.ensureVisible(start);
  await tester.tap(start);
  await tester.pumpAndSettle();
  expect(client.starts, 1);
  expect(find.text(_warning), findsOneWidget);
  expect(client.confirmed, isEmpty);
}

void main() {
  test(
    'sends authenticated CSRF-protected session and menu requests',
    () async {
      final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
      addTearDown(() => server.close(force: true));
      const prefix = '/spring/api/v1/rf';
      const csrf = 'fixture_csrf-token=';
      final requests = <String>[];
      server.listen((request) async {
        final route = '${request.method} ${request.uri.path}';
        requests.add(route);
        final response = request.response;
        expect(
          request.headers.value(HttpHeaders.authorizationHeader),
          'Basic ${base64Encode(utf8.encode('user:fixture-password'))}',
        );
        if (request.method == 'GET') {
          expect(request.uri.path, '$prefix/csrf');
          response.cookies.add(Cookie('JSESSIONID', 'fixture-session'));
          response.write(
            jsonEncode({'headerName': 'X-CSRF-TOKEN', 'token': csrf}),
          );
        } else {
          expect(request.headers.value('X-CSRF-TOKEN'), csrf);
          expect(request.cookies.single.name, 'JSESSIONID');
          expect(request.cookies.single.value, 'fixture-session');
          switch (route) {
            case 'POST $prefix/sessions':
              expect(jsonDecode(await utf8.decoder.bind(request).join()), {
                'connectionId': 1,
              });
              response.statusCode = HttpStatus.created;
              response.write(jsonEncode(_envelope(pending: true)));
            case 'POST $prefix/sessions/$_sessionId/confirm-replacement':
              expect(jsonDecode(await utf8.decoder.bind(request).join()), {
                'screenRevision': 1,
                'decision': 'YES',
              });
              response.write(jsonEncode(_envelope(pending: false)));
            case 'POST $prefix/sessions/$_sessionId/menu-choice':
              final payload = jsonDecode(
                await utf8.decoder.bind(request).join(),
              );
              final revision = payload['screenRevision'] as int;
              expect(payload, {
                'screenRevision': revision,
                'choice': revision == 2 ? 2 : 4,
              });
              response.write(jsonEncode(_navigationEnvelope(revision + 1)));
            case 'POST $prefix/sessions/$_sessionId/putaway-entry':
              final payload = jsonDecode(
                await utf8.decoder.bind(request).join(),
              );
              final revision = payload['screenRevision'] as int;
              expect(payload, {
                'screenRevision': revision,
                'value': revision == 4 ? 'TEST-LPN' : 'TEST-BIN',
              });
              response.write(jsonEncode(_submittedEnvelope(revision + 1)));
            case 'DELETE $prefix/sessions/$_sessionId':
              response.statusCode = HttpStatus.noContent;
            default:
              fail('Unexpected route $route');
          }
        }
        await response.close();
      });

      final client = HttpOverrides.runWithHttpOverrides(
        () => RfSessionApi(
          Uri.parse('http://127.0.0.1:${server.port}/spring/'),
          'user',
          'fixture-password',
        ),
        _LoopbackHttpOverrides(),
      );
      addTearDown(client.dispose);
      final opened = await client.start();
      expect(opened.dialog?.canReplace, isTrue);
      expect(requests, ['GET $prefix/csrf', 'POST $prefix/sessions']);
      final menu = await client.confirmReplacement(opened);
      expect(menu.menuItems.single.label, 'Inbound');
      expect(menu.revision, 2);
      final inbound = await client.selectMenuItem(menu, 2);
      expect(inbound.menuItems.first.choice, isNull);
      final lpn = await client.selectMenuItem(inbound, 4);
      expect(lpn.configuration?.title, 'User Directed Putaway');
      final location = await client.submitPutawayEntry(lpn, 'TEST-LPN');
      expect(location.putawayStep, RfPutawayStep.location);
      expect(location.details.first.value, 'TEST-LPN');
      final returned = await client.submitPutawayEntry(location, 'TEST-BIN');
      expect(returned.notice, 'Oracle returned to LPN entry.');
      await client.close(returned);
      expect(requests, [
        'GET $prefix/csrf',
        'POST $prefix/sessions',
        'GET $prefix/csrf',
        'POST $prefix/sessions/$_sessionId/confirm-replacement',
        'GET $prefix/csrf',
        'POST $prefix/sessions/$_sessionId/menu-choice',
        'GET $prefix/csrf',
        'POST $prefix/sessions/$_sessionId/menu-choice',
        'GET $prefix/csrf',
        'POST $prefix/sessions/$_sessionId/putaway-entry',
        'GET $prefix/csrf',
        'POST $prefix/sessions/$_sessionId/putaway-entry',
        'GET $prefix/csrf',
        'DELETE $prefix/sessions/$_sessionId',
      ]);
    },
  );

  testWidgets('scanner Enter submits the LPN and location once per screen', (
    tester,
  ) async {
    final client = _FixtureClient();
    await _openFromConnection(tester, client);
    await tester.tap(find.text('Yes, replace session'));
    await tester.pumpAndSettle();
    await tester.tap(find.widgetWithText(ListTile, 'Inbound'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('User Directed Putaway'));
    await tester.pumpAndSettle();

    final lpn = find.byKey(const ValueKey('textLPN'));
    await tester.enterText(lpn, 'test-lpn');
    await tester.sendKeyEvent(LogicalKeyboardKey.enter);
    await tester.pumpAndSettle();
    expect(find.text('Curr locn: TEST-STAGING'), findsOneWidget);
    final location = find.byKey(const ValueKey('location'));
    expect(tester.widget<TextField>(location).focusNode!.hasFocus, isTrue);
    await tester.enterText(location, 'test-bin');
    await tester.tap(find.text('Move LPN'));
    await tester.tap(find.text('Move LPN'));
    await tester.pumpAndSettle();

    expect(client.submitted, [(4, 'TEST-LPN'), (5, 'TEST-BIN')]);
    expect(find.text('Oracle returned to LPN entry.'), findsOneWidget);
    expect(tester.widget<TextField>(lpn).controller!.text, isEmpty);
  });

  testWidgets(
    'requires explicit confirmation, opens Inbound and renders the LPN page',
    (tester) async {
      final client = _FixtureClient();
      await _openFromConnection(tester, client);
      final yes = find.text('Yes, replace session');
      await tester.tap(yes);
      await tester.tap(yes);
      await tester.pumpAndSettle();
      expect(client.confirmed, [1]);
      expect(find.text('Oracle RF menu'), findsOneWidget);
      await tester.tap(find.widgetWithText(ListTile, 'Inbound'));
      await tester.pumpAndSettle();
      expect(find.text('Inbound'), findsOneWidget);
      final unavailable = find.widgetWithText(
        ListTile,
        'Another Inbound Screen',
      );
      expect(tester.widget<ListTile>(unavailable).onTap, isNull);
      await tester.tap(find.text('User Directed Putaway'));
      await tester.tap(find.text('User Directed Putaway'));
      await tester.pumpAndSettle();
      expect(client.selected, [(2, 2), (3, 4)]);
      expect(find.text('LPN:'), findsOneWidget);
      expect(
        tester
            .widget<TextField>(find.byKey(const ValueKey('textLPN')))
            .focusNode!
            .hasFocus,
        isTrue,
      );
      await tester.tap(find.text('Close app session'));
      await tester.pumpAndSettle();
      expect(client.closed, [4]);
      expect(find.text('Connect to WMS'), findsOneWidget);
    },
  );

  testWidgets('allows leaving a prompt alone without confirming', (
    tester,
  ) async {
    final client = _FixtureClient(canRespond: false);
    await _openFromConnection(tester, client);
    expect(find.text('Yes, replace session'), findsNothing);
    await tester.tap(find.text('Leave existing session alone'));
    await tester.pumpAndSettle();
    expect(client.confirmed, isEmpty);
    expect(client.closed, [1]);
    expect(find.text('Connect to WMS'), findsOneWidget);
  });

  testWidgets('blocks another confirmation when the result is unclear', (
    tester,
  ) async {
    final client = _FixtureClient(unknownConfirmation: true);
    await _openFromConnection(tester, client);
    await tester.tap(find.text('Yes, replace session'));
    await tester.pumpAndSettle();
    expect(client.confirmed, [1]);
    expect(find.text('Confirmation outcome is unknown.'), findsOneWidget);
    expect(find.text('Yes, replace session'), findsNothing);
    expect(find.text('Close app session'), findsOneWidget);
  });
}
