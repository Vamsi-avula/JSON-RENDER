import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'screen_config.dart';

class ScreenRenderer extends StatelessWidget {
  const ScreenRenderer({
    super.key,
    required this.config,
    this.footer,
    this.header = const [],
    this.onSubmit,
    this.submitLabel = 'Check input',
    this.inputBlocked = false,
  });

  final ScreenConfig config;
  final Widget? footer;
  final List<Widget> header;
  final ValueChanged<String>? onSubmit;
  final String submitLabel;
  final bool inputBlocked;

  @override
  Widget build(BuildContext context) {
    final fields = _fields(config.root).toList();
    final initialField = fields.where((field) => !field.readOnly).firstOrNull;
    return Scaffold(
      appBar: AppBar(
        title: Text(config.title),
        automaticallyImplyLeading: footer == null,
      ),
      body: SafeArea(
        child: Center(
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 540),
            child: ListView(
              padding: const EdgeInsets.all(20),
              children: [
                ...header,
                const Padding(
                  padding: EdgeInsets.only(bottom: 16),
                  child: Text(
                    'Scan a barcode or enter the value, then press Enter.',
                  ),
                ),
                _render(config.root, initialField, fields.length == 1),
                if (footer case final actions?) actions,
              ],
            ),
          ),
        ),
      ),
    );
  }

  Iterable<FieldConfig> _fields(ScreenNode node) sync* {
    if (node.field case final field?) yield field;
    for (final child in node.children) {
      yield* _fields(child);
    }
  }

  Widget _render(
    ScreenNode node,
    FieldConfig? initialField,
    bool showCheckButton,
  ) {
    if (node.field case final field?) {
      return _ScanField(
        config: field,
        autofocus: identical(field, initialField),
        showCheckButton: showCheckButton,
        onSubmit: onSubmit,
        submitLabel: onSubmit == null ? 'Check input' : submitLabel,
        blocked: inputBlocked,
      );
    }
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        for (final child in node.children)
          _render(child, initialField, showCheckButton),
      ],
    );
  }
}

class _ScanField extends StatefulWidget {
  const _ScanField({
    required this.config,
    required this.autofocus,
    required this.showCheckButton,
    required this.onSubmit,
    required this.submitLabel,
    required this.blocked,
  });

  final FieldConfig config;
  final bool autofocus;
  final bool showCheckButton;
  final ValueChanged<String>? onSubmit;
  final String submitLabel;
  final bool blocked;

  @override
  State<_ScanField> createState() => _ScanFieldState();
}

class _ScanFieldState extends State<_ScanField> {
  final _controller = TextEditingController();
  final _focus = FocusNode();
  String? _error;
  bool _accepted = false;

  @override
  void dispose() {
    _controller.dispose();
    _focus.dispose();
    super.dispose();
  }

  void _submit() {
    final config = widget.config;
    if (config.readOnly || widget.blocked) return;
    final value = _controller.text;
    final limit = config.maxLength;
    String? error;
    if (config.requiredInput && value.trim().isEmpty) {
      error = 'A value is required.';
    } else if (limit != null && value.characters.length > limit) {
      error = 'Use at most $limit characters.';
    }
    final submit = widget.onSubmit;
    setState(() {
      _error = error;
      _accepted = submit == null && error == null && value.trim().isNotEmpty;
    });
    if (submit != null && error == null) {
      submit(value);
      return;
    }
    _focus.requestFocus();
    _controller.selection = TextSelection(
      baseOffset: 0,
      extentOffset: value.length,
    );
  }

  TextEditingValue _applyCase(
    TextEditingValue oldValue,
    TextEditingValue newValue,
  ) {
    if (!newValue.composing.isCollapsed) return newValue;
    final convert = switch (widget.config.alterCase) {
      'Uppercase' => (String text) => text.toUpperCase(),
      'Lowercase' => (String text) => text.toLowerCase(),
      _ => (String text) => text,
    };
    final text = convert(newValue.text);
    if (text == newValue.text) return newValue;
    int offset(int position) => position < 0
        ? position
        : convert(newValue.text.substring(0, position)).length;
    return TextEditingValue(
      text: text,
      selection: TextSelection(
        baseOffset: offset(newValue.selection.baseOffset),
        extentOffset: offset(newValue.selection.extentOffset),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final config = widget.config;
    return Padding(
      padding: const EdgeInsets.only(bottom: 16),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Focus(
            canRequestFocus: false,
            skipTraversal: true,
            onKeyEvent: (_, event) {
              if (!config.readOnly &&
                  (event.logicalKey == LogicalKeyboardKey.enter ||
                      event.logicalKey == LogicalKeyboardKey.numpadEnter)) {
                if (event is KeyDownEvent) _submit();
                return KeyEventResult.handled;
              }
              return KeyEventResult.ignored;
            },
            child: TextField(
              key: ValueKey(config.id),
              controller: _controller,
              focusNode: _focus,
              autofocus: widget.autofocus,
              readOnly: config.readOnly || widget.blocked,
              autocorrect: false,
              enableSuggestions: false,
              textInputAction: TextInputAction.done,
              inputFormatters: [TextInputFormatter.withFunction(_applyCase)],
              onEditingComplete: _submit,
              onChanged: (_) {
                if (_accepted || _error != null) {
                  setState(() {
                    _accepted = false;
                    _error = null;
                  });
                }
              },
              maxLength: config.maxLength,
              maxLengthEnforcement: MaxLengthEnforcement.none,
              decoration: InputDecoration(
                labelText: config.label,
                errorText: _error,
                prefixIcon: config.barcode
                    ? const Icon(Icons.qr_code_scanner)
                    : null,
              ),
            ),
          ),
          if (!config.readOnly && widget.showCheckButton)
            Align(
              alignment: Alignment.centerRight,
              child: FilledButton(
                onPressed: widget.blocked ? null : _submit,
                child: Text(widget.submitLabel),
              ),
            ),
          if (_accepted)
            Semantics(
              liveRegion: true,
              child: const Text('Input accepted locally.'),
            ),
        ],
      ),
    );
  }
}
