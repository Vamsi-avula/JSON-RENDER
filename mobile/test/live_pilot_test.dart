import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:wms_renderer/screen_api.dart';
import 'package:wms_renderer/screen_renderer.dart';

class _LiveHttpOverrides extends HttpOverrides {}

void main() {
  final environment = Platform.environment;
  final url = environment['WMS_SMOKE_BASE_URL'];

  testWidgets(
    'renders the saved backend version and validates a test scan',
    (tester) async {
      final version = int.parse(environment['WMS_SMOKE_VERSION'] ?? '1');
      final username = environment['WMS_SMOKE_USERNAME'] ?? 'user';
      final password = environment['WMS_SMOKE_PASSWORD'];
      expect(
        password,
        isNotNull,
        reason: 'Set WMS_SMOKE_PASSWORD for the live test.',
      );
      final config = await tester.runAsync(
        () => HttpOverrides.runWithHttpOverrides(
          () =>
              fetchScreen(parseBackendUrl(url!), version, username, password!),
          _LiveHttpOverrides(),
        ),
      );
      expect(config, isNotNull);
      await tester.pumpWidget(
        MaterialApp(home: ScreenRenderer(config: config!)),
      );
      await tester.pumpAndSettle();

      expect(find.text('User Directed Putaway'), findsOneWidget);
      final input = find.byKey(const ValueKey('textLPN'));
      final field = tester.widget<TextField>(input);
      expect(field.focusNode!.hasFocus, isTrue);
      await tester.enterText(input, 'pilot-lpn-001');
      await tester.sendKeyEvent(LogicalKeyboardKey.enter);
      await tester.pump();
      expect(field.controller!.text, 'PILOT-LPN-001');
      expect(find.text('Input accepted locally.'), findsOneWidget);
    },
    skip: url == null,
  );
}
