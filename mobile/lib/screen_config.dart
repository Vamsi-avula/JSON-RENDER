class ScreenConfig {
  const ScreenConfig({required this.title, required this.root});

  final String title;
  final ScreenNode root;

  factory ScreenConfig.fromResponse(Object? response) {
    final configuration = _object(_object(response)['configuration']);
    final root = ScreenNode.parse(configuration);
    final title = _object(configuration['properties'])['title'];
    if (root.type != 'Page' || title is! String || title.trim().isEmpty) {
      throw const FormatException('The configuration needs a titled Page.');
    }
    return ScreenConfig(title: title, root: root);
  }
}

class ScreenNode {
  const ScreenNode._(this.type, this.children, {this.field});

  final String type;
  final List<ScreenNode> children;
  final FieldConfig? field;

  factory ScreenNode.parse(Object? value, [int depth = 0]) {
    if (depth > 24) {
      throw const FormatException('The screen is nested too deeply.');
    }
    final node = _object(value);
    final type = node['type'];
    final children = node['children'] ?? const [];
    if (children is! List) {
      throw const FormatException('Component children must be an array.');
    }
    switch (type) {
      case 'Page':
      case 'Content':
      case 'Div':
        return ScreenNode._(
          type as String,
          List.unmodifiable(
            children.map((child) => ScreenNode.parse(child, depth + 1)),
          ),
        );
      case 'TextInput':
        if (children.isNotEmpty) {
          throw const FormatException('A TextInput cannot contain components.');
        }
        return ScreenNode._(
          'TextInput',
          const [],
          field: FieldConfig.parse(node['properties']),
        );
      default:
        throw const FormatException(
          'The screen contains an unsupported component.',
        );
    }
  }
}

class FieldConfig {
  const FieldConfig({
    required this.id,
    required this.label,
    required this.requiredInput,
    required this.readOnly,
    required this.alterCase,
    this.barcode = true,
    this.maxLength,
  });

  final String id;
  final String label;
  final bool requiredInput;
  final bool readOnly;
  final String alterCase;
  final bool barcode;
  final int? maxLength;

  factory FieldConfig.parse(Object? value) {
    final properties = _object(value);
    final id = properties['id'];
    final label = properties['label'];
    final maxLength = properties['_maxLength'];
    final alterCase = properties['_alterCase'] ?? 'None';
    if (id is! String ||
        id.isEmpty ||
        (label != null && label is! String) ||
        (maxLength != null && (maxLength is! int || maxLength < 1)) ||
        !const ['None', 'Uppercase', 'Lowercase'].contains(alterCase)) {
      throw const FormatException('A text input has invalid properties.');
    }
    return FieldConfig(
      id: id,
      label: label as String? ?? id,
      requiredInput: _flag(properties['_required']),
      readOnly: _flag(properties['_readOnly']),
      alterCase: alterCase as String,
      barcode: _flag(properties['_barcode'] ?? true),
      maxLength: maxLength as int?,
    );
  }
}

Map<String, dynamic> _object(Object? value) {
  if (value is Map<String, dynamic>) return value;
  throw const FormatException('A configuration object is missing or invalid.');
}

bool _flag(Object? value) => switch (value) {
  true || 'true' || 'Y' => true,
  null || false || 'false' || 'N' => false,
  _ => throw const FormatException('A component flag is invalid.'),
};
