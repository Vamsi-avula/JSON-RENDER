import 'dart:async';

import 'package:flutter/material.dart';

import 'rf_session_api.dart';
import 'screen_renderer.dart';

class RfSessionScreen extends StatefulWidget {
  const RfSessionScreen({super.key, required this.client});

  final RfSessionClient client;

  @override
  State<RfSessionScreen> createState() => _RfSessionScreenState();
}

class _RfSessionScreenState extends State<RfSessionScreen> {
  RfSessionView? _session;
  String? _error;
  bool _busy = true;
  bool _confirmationBlocked = false;
  bool _navigationBlocked = false;

  @override
  void initState() {
    super.initState();
    unawaited(_start());
  }

  Future<void> _start() async {
    try {
      final session = await widget.client.start();
      if (!mounted) return;
      setState(() => _session = session);
    } on RfSessionFailure catch (error) {
      if (mounted) setState(() => _error = error.message);
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _confirm(RfSessionView session) async {
    if (_busy || _confirmationBlocked || _session != session) return;
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      final updated = await widget.client.confirmReplacement(session);
      if (!mounted) return;
      setState(() => _session = updated);
    } on RfSessionFailure catch (error) {
      if (!mounted) return;
      setState(() {
        _confirmationBlocked = true;
        _error = error.message;
      });
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _close(RfSessionView session) async {
    if (_busy || _session != session) return;
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      await widget.client.close(session);
      if (!mounted) return;
      setState(() => _session = null);
      Navigator.of(context).pop();
    } on RfSessionFailure catch (error) {
      if (mounted) setState(() => _error = error.message);
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _advance(
    RfSessionView session,
    Future<RfSessionView> Function() action,
  ) async {
    if (_busy || _navigationBlocked || _session != session) return;
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      final updated = await action();
      if (mounted) setState(() => _session = updated);
    } on RfSessionFailure catch (error) {
      if (!mounted) return;
      setState(() {
        _navigationBlocked = error.blocksNavigation;
        _error = error.message;
      });
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  void dispose() {
    widget.client.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final session = _session;
    final dialog = session?.dialog;
    final colors = Theme.of(context).colorScheme;
    final error = _error;
    final feedback = <Widget>[
      if (_busy) const LinearProgressIndicator(),
      if (error != null)
        Padding(
          padding: const EdgeInsets.only(bottom: 16),
          child: Semantics(
            liveRegion: true,
            child: Text(error, style: TextStyle(color: colors.error)),
          ),
        ),
    ];
    final closeButton = session == null
        ? null
        : OutlinedButton(
            onPressed: _busy ? null : () => _close(session),
            child: Text(
              dialog != null && !_confirmationBlocked
                  ? 'Leave existing session alone'
                  : 'Close app session',
            ),
          );
    if (session?.configuration case final config?) {
      final current = session!;
      final step = current.putawayStep;
      return PopScope(
        canPop: false,
        child: ScreenRenderer(
          key: ValueKey(current.revision),
          config: config,
          header: [
            if (current.mode == 'MOCK' && step != null)
              const Padding(
                padding: EdgeInsets.only(bottom: 12),
                child: Text('Mock session'),
              ),
            if (current.notice case final notice?)
              Padding(
                padding: const EdgeInsets.only(bottom: 12),
                child: Semantics(liveRegion: true, child: Text(notice)),
              ),
            for (final detail in current.details)
              Padding(
                padding: const EdgeInsets.only(bottom: 8),
                child: Text(
                  '${detail.label} ${detail.value.isEmpty ? '—' : detail.value}',
                ),
              ),
            if (current.details.isNotEmpty) const SizedBox(height: 12),
          ],
          submitLabel: step == RfPutawayStep.location
              ? 'Move LPN'
              : 'Look up LPN',
          onSubmit: step == null
              ? null
              : (value) => _advance(
                  current,
                  () => widget.client.submitPutawayEntry(current, value),
                ),
          inputBlocked: _busy || _navigationBlocked,
          footer: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [...feedback, closeButton!],
          ),
        ),
      );
    }
    return PopScope(
      canPop: !_busy && session == null,
      child: Scaffold(
        appBar: AppBar(
          automaticallyImplyLeading: false,
          title: Text(session?.title ?? 'RF session'),
        ),
        body: SafeArea(
          child: Center(
            child: ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 480),
              child: ListView(
                padding: const EdgeInsets.all(20),
                children: [
                  ...feedback,
                  if (_busy && session == null)
                    const Padding(
                      padding: EdgeInsets.only(top: 16),
                      child: Text('Starting RF session…'),
                    ),
                  if (session == null && !_busy)
                    OutlinedButton(
                      onPressed: () => Navigator.of(context).pop(),
                      child: const Text('Back to connection'),
                    ),
                  if (session != null) ...[
                    if (session.mode == 'MOCK') const Text('Mock session'),
                    if (dialog != null) ...[
                      Text(
                        dialog.message,
                        style: Theme.of(context).textTheme.titleMedium,
                      ),
                      const SizedBox(height: 16),
                      if (dialog.canReplace && !_confirmationBlocked)
                        FilledButton(
                          onPressed: _busy ? null : () => _confirm(session),
                          child: const Text('Yes, replace session'),
                        ),
                      if (!dialog.canReplace)
                        const Text('Handle this prompt in Oracle WMS.'),
                    ] else ...[
                      for (final item in session.menuItems)
                        ListTile(
                          contentPadding: EdgeInsets.zero,
                          title: Text(item.label),
                          enabled:
                              item.choice != null &&
                              !_busy &&
                              !_navigationBlocked,
                          trailing: item.choice == null
                              ? null
                              : const Icon(Icons.chevron_right),
                          onTap:
                              item.choice == null || _busy || _navigationBlocked
                              ? null
                              : () => _advance(
                                  session,
                                  () => widget.client.selectMenuItem(
                                    session,
                                    item.choice!,
                                  ),
                                ),
                        ),
                    ],
                    const SizedBox(height: 16),
                    closeButton!,
                  ],
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}
