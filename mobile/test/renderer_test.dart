import 'dart:convert';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:wms_renderer/main.dart';
import 'package:wms_renderer/screen_api.dart';
import 'package:wms_renderer/screen_config.dart';
import 'package:wms_renderer/screen_renderer.dart';

const response = '''
{
  "versionId": 1,
  "configuration": {
    "type": "Page",
    "properties": {"title": "User Directed Putaway"},
    "children": [{
      "type": "Content",
      "children": [{
        "type": "TextInput",
        "properties": {
          "id": "textLPN", "label": "LPN:", "_required": true,
          "_readOnly": false, "_alterCase": "Uppercase", "_maxLength": 30
        }
      }]
    }]
  }
}
''';

class _LoopbackHttpOverrides extends HttpOverrides {
  @override
  HttpClient createHttpClient(SecurityContext? context) =>
      super.createHttpClient(context)..findProxy = (_) => 'DIRECT';
}

void main() {
  test(
    'fetches the pilot envelope using the chosen version and credentials',
    () async {
      final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
      addTearDown(() => server.close(force: true));
      final requestReceived = server.first;
      final config = HttpOverrides.runWithHttpOverrides(
        () => fetchScreen(
          Uri.parse('http://127.0.0.1:${server.port}/spring/'),
          1,
          'user',
          'fixture-password',
        ),
        _LoopbackHttpOverrides(),
      );
      final request = await requestReceived;
      expect(request.uri.path, '/spring/api/v1/pilot/lpn-entry/versions/1');
      expect(
        request.headers.value(HttpHeaders.authorizationHeader),
        'Basic ${base64Encode(utf8.encode('user:fixture-password'))}',
      );
      request.response.write(response);
      await request.response.close();
      expect((await config).title, 'User Directed Putaway');
    },
  );

  testWidgets('loads and renders the server configuration', (tester) async {
    await tester.pumpWidget(
      WmsRendererApp(
        loadScreen: (base, version, user, password) async {
          expect(base, Uri.parse('https://warehouse.example'));
          expect(version, 1);
          expect(user, 'user');
          expect(password, 'fixture-password');
          return ScreenConfig.fromResponse(jsonDecode(response));
        },
      ),
    );
    final fields = find.byType(TextFormField);
    await tester.enterText(fields.at(0), 'https://warehouse.example');
    await tester.enterText(fields.at(3), 'fixture-password');
    final load = find.text('Load screen');
    await tester.ensureVisible(load);
    await tester.tap(load);
    await tester.pumpAndSettle();
    expect(find.text('User Directed Putaway'), findsOneWidget);
    expect(find.text('LPN:'), findsOneWidget);
  });

  testWidgets('receiving starts at Dock and honors the five field settings', (
    tester,
  ) async {
    final configuration = ScreenConfig.fromResponse(
      jsonDecode('''
      {"configuration": {"type": "Page", "properties": {"title": "Inbound Shipment Receiving"}, "children": [
        {"type": "TextInput", "properties": {"id": "dock", "label": "Dock:", "_maxLength": 20,
          "_alterCase": "Uppercase", "_barcode": false}},
        {"type": "TextInput", "properties": {"id": "shipment", "label": "Shipment:", "_barcode": true}},
        {"type": "TextInput", "properties": {"id": "trailer", "label": "Trailer:", "_barcode": true}},
        {"type": "TextInput", "properties": {"id": "shipmentType", "label": "Shpmt Type:",
          "_readOnly": true, "_barcode": false}},
        {"type": "TextInput", "properties": {"id": "lpn", "label": "LPN:", "_required": true, "_barcode": true}}
      ]}}
      '''),
    );
    await tester.pumpWidget(
      MaterialApp(home: ScreenRenderer(config: configuration)),
    );
    await tester.pumpAndSettle();

    final fields = tester
        .widgetList<TextField>(find.byType(TextField))
        .toList();
    expect(fields.map((field) => field.decoration!.labelText), [
      'Dock:',
      'Shipment:',
      'Trailer:',
      'Shpmt Type:',
      'LPN:',
    ]);
    expect(fields.first.focusNode!.hasFocus, isTrue);
    expect(fields.first.maxLength, 20);
    expect(fields[3].readOnly, isTrue);
    expect(find.byIcon(Icons.qr_code_scanner), findsNWidgets(3));
    await tester.enterText(find.byKey(const ValueKey('dock')), 'dock-01');
    expect(fields.first.controller!.text, 'DOCK-01');

    final lpn = find.byKey(const ValueKey('lpn'));
    await tester.ensureVisible(lpn);
    await tester.tap(lpn);
    await tester.sendKeyEvent(LogicalKeyboardKey.enter);
    await tester.pump();
    expect(find.text('A value is required.'), findsOneWidget);
  });

  testWidgets(
    'validates keyboard-wedge input and stays ready for another scan',
    (tester) async {
      await tester.pumpWidget(
        MaterialApp(
          home: ScreenRenderer(
            config: ScreenConfig.fromResponse(jsonDecode(response)),
          ),
        ),
      );
      await tester.pumpAndSettle();
      final input = find.byKey(const ValueKey('textLPN'));
      final field = tester.widget<TextField>(input);
      expect(field.focusNode!.hasFocus, isTrue);

      await tester.sendKeyEvent(LogicalKeyboardKey.enter);
      await tester.pump();
      expect(find.text('A value is required.'), findsOneWidget);

      final overlong = List.filled(31, 'x').join();
      await tester.enterText(input, overlong);
      await tester.sendKeyEvent(LogicalKeyboardKey.enter);
      await tester.pump();
      expect(find.text('Use at most 30 characters.'), findsOneWidget);
      expect(field.controller!.text.length, 31);

      await tester.enterText(input, 'lpn-001');
      await tester.sendKeyEvent(LogicalKeyboardKey.enter);
      await tester.pump();
      expect(field.controller!.text, 'LPN-001');
      expect(find.text('Input accepted locally.'), findsOneWidget);
      expect(field.focusNode!.hasFocus, isTrue);
      expect(
        field.controller!.selection,
        const TextSelection(baseOffset: 0, extentOffset: 7),
      );
    },
  );
}
