import 'dart:async';
import 'dart:io';

import 'package:flutter/material.dart';

import 'rf_session_api.dart';
import 'rf_session_screen.dart';
import 'screen_api.dart';
import 'screen_renderer.dart';

void main() => runApp(const WmsRendererApp());

class WmsRendererApp extends StatelessWidget {
  const WmsRendererApp({
    super.key,
    this.loadScreen = fetchScreen,
    this.createRfClient = RfSessionApi.new,
  });

  final LoadScreen loadScreen;
  final CreateRfSessionClient createRfClient;

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'WMS Renderer',
      theme: ThemeData(
        colorScheme: ColorScheme.fromSeed(seedColor: const Color(0xff135345)),
        inputDecorationTheme: const InputDecorationTheme(
          border: OutlineInputBorder(),
        ),
      ),
      home: ConnectionScreen(
        loadScreen: loadScreen,
        createRfClient: createRfClient,
      ),
    );
  }
}

class ConnectionScreen extends StatefulWidget {
  const ConnectionScreen({
    super.key,
    required this.loadScreen,
    required this.createRfClient,
  });

  final LoadScreen loadScreen;
  final CreateRfSessionClient createRfClient;

  @override
  State<ConnectionScreen> createState() => _ConnectionScreenState();
}

class _ConnectionScreenState extends State<ConnectionScreen> {
  final _form = GlobalKey<FormState>();
  final _url = TextEditingController(
    text: const String.fromEnvironment('WMS_BASE_URL'),
  );
  final _version = TextEditingController(text: '1');
  final _username = TextEditingController(text: 'user');
  final _password = TextEditingController();
  bool _loading = false;
  bool _rfRouteOpen = false;
  String? _error;

  @override
  void dispose() {
    _url.dispose();
    _version.dispose();
    _username.dispose();
    _password.dispose();
    super.dispose();
  }

  Future<void> _load() async {
    if (_loading || _rfRouteOpen || !_form.currentState!.validate()) return;
    final version = int.tryParse(_version.text.trim());
    if (version == null || version < 1) {
      setState(() => _error = 'Enter a positive screen version.');
      return;
    }
    setState(() {
      _loading = true;
      _error = null;
    });
    try {
      final config = await widget.loadScreen(
        parseBackendUrl(_url.text),
        version,
        _username.text.trim(),
        _password.text,
      );
      if (!mounted) return;
      _password.clear();
      unawaited(
        Navigator.of(context).push<void>(
          MaterialPageRoute(builder: (_) => ScreenRenderer(config: config)),
        ),
      );
    } on FormatException catch (error) {
      if (mounted) setState(() => _error = error.message);
    } on TimeoutException {
      if (mounted)
        setState(() => _error = 'The backend did not respond in time.');
    } on IOException {
      if (mounted) setState(() => _error = 'Could not connect to the backend.');
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  Future<void> _startRf() async {
    if (_loading || _rfRouteOpen || !_form.currentState!.validate()) return;
    final client = widget.createRfClient(
      parseBackendUrl(_url.text),
      _username.text.trim(),
      _password.text,
    );
    FocusScope.of(context).unfocus();
    _password.clear();
    setState(() {
      _rfRouteOpen = true;
      _error = null;
    });
    try {
      await Navigator.of(context).push<void>(
        MaterialPageRoute(builder: (_) => RfSessionScreen(client: client)),
      );
    } finally {
      if (mounted) setState(() => _rfRouteOpen = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Connect to WMS')),
      body: SafeArea(
        child: Center(
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 480),
            child: Form(
              key: _form,
              child: ListView(
                shrinkWrap: true,
                padding: const EdgeInsets.all(20),
                children: [
                  TextFormField(
                    controller: _url,
                    decoration: const InputDecoration(labelText: 'Backend URL'),
                    keyboardType: TextInputType.url,
                    autocorrect: false,
                    validator: (value) {
                      try {
                        parseBackendUrl(value ?? '');
                        return null;
                      } on FormatException catch (error) {
                        return error.message;
                      }
                    },
                  ),
                  const SizedBox(height: 16),
                  TextFormField(
                    controller: _version,
                    decoration: const InputDecoration(
                      labelText: 'Screen version',
                    ),
                    keyboardType: TextInputType.number,
                  ),
                  const SizedBox(height: 16),
                  TextFormField(
                    controller: _username,
                    decoration: const InputDecoration(labelText: 'Username'),
                    autocorrect: false,
                    validator: (value) =>
                        value == null ||
                            value.trim().isEmpty ||
                            value.contains(':')
                        ? 'Enter a valid username.'
                        : null,
                  ),
                  const SizedBox(height: 16),
                  TextFormField(
                    controller: _password,
                    decoration: const InputDecoration(labelText: 'Password'),
                    obscureText: true,
                    autocorrect: false,
                    enableSuggestions: false,
                    validator: (value) => value == null || value.isEmpty
                        ? 'Enter a password.'
                        : null,
                  ),
                  const SizedBox(height: 20),
                  FilledButton.icon(
                    onPressed: _loading || _rfRouteOpen ? null : _startRf,
                    icon: const Icon(Icons.login),
                    label: const Text('Start RF session'),
                  ),
                  const SizedBox(height: 8),
                  OutlinedButton.icon(
                    onPressed: _loading || _rfRouteOpen ? null : _load,
                    icon: _loading
                        ? const SizedBox.square(
                            dimension: 18,
                            child: CircularProgressIndicator(strokeWidth: 2),
                          )
                        : const Icon(Icons.arrow_forward),
                    label: Text(_loading ? 'Loading screen' : 'Load screen'),
                  ),
                  if (_error != null)
                    Padding(
                      padding: const EdgeInsets.only(top: 12),
                      child: Text(
                        _error!,
                        style: TextStyle(
                          color: Theme.of(context).colorScheme.error,
                        ),
                      ),
                    ),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}
