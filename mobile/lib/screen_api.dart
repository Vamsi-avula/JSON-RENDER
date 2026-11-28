import 'dart:convert';
import 'dart:io';

import 'package:flutter/foundation.dart';

import 'screen_config.dart';

typedef LoadScreen =
    Future<ScreenConfig> Function(
      Uri base,
      int version,
      String username,
      String password,
    );

Future<ScreenConfig> fetchScreen(
  Uri base,
  int version,
  String username,
  String password,
) async {
  const timeout = Duration(seconds: 12);
  final client = HttpClient()..connectionTimeout = timeout;
  try {
    return await _fetch(
      client,
      base,
      version,
      username,
      password,
    ).timeout(timeout);
  } finally {
    client.close(force: true);
  }
}

Uri parseBackendUrl(String input) {
  final uri = Uri.tryParse(input.trim());
  if (uri == null ||
      (uri.scheme != 'https' && !(kDebugMode && uri.scheme == 'http')) ||
      uri.host.isEmpty ||
      uri.userInfo.isNotEmpty ||
      uri.hasQuery ||
      uri.hasFragment) {
    throw const FormatException(
      'Enter a valid backend URL. Installed release builds require HTTPS.',
    );
  }
  return uri;
}

Future<ScreenConfig> _fetch(
  HttpClient client,
  Uri base,
  int version,
  String username,
  String password,
) async {
  final prefix = base.path.replaceFirst(RegExp(r'/+$'), '');
  final url = base.replace(
    path: '$prefix/api/v1/pilot/lpn-entry/versions/$version',
  );
  final request = await client.getUrl(url);
  request.followRedirects = false;
  request.headers.set(HttpHeaders.acceptHeader, 'application/json');
  request.headers.set(
    HttpHeaders.authorizationHeader,
    'Basic ${base64Encode(utf8.encode('$username:$password'))}',
  );
  final response = await request.close();
  switch (response.statusCode) {
    case 200:
      break;
    case 401:
    case 403:
      throw const FormatException(
        'Access denied. Check your credentials and the backend profile.',
      );
    case 404:
      throw const FormatException('That screen version was not found.');
    default:
      throw FormatException(
        'The backend returned HTTP ${response.statusCode}.',
      );
  }
  final bytes = <int>[];
  await for (final chunk in response) {
    if (bytes.length + chunk.length > 64 * 1024) {
      throw const FormatException('The screen configuration is too large.');
    }
    bytes.addAll(chunk);
  }
  return ScreenConfig.fromResponse(jsonDecode(utf8.decode(bytes)));
}
