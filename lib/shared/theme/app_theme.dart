import 'package:flutter/material.dart';

import 'app_colors.dart';

/// Warm, minimal theme: sand/charcoal background, a single terracotta accent, flat surfaces.
class AppTheme {
  const AppTheme._();

  static const String _sans = 'Manrope';
  static const String mono = 'JetBrainsMono';

  static ThemeData light() => _build(
    brightness: Brightness.light,
    bg: const Color(0xFFF6F2EC),
    surface: const Color(0xFFFFFFFF),
    text: const Color(0xFF1F1B16),
    textDim: const Color(0xFF6F665B),
    primary: const Color(0xFFC8572E),
    onPrimary: Colors.white,
    error: const Color(0xFFB3412F),
    extras: AppColors.light,
  );

  static ThemeData dark() => _build(
    brightness: Brightness.dark,
    bg: const Color(0xFF16130F),
    surface: const Color(0xFF211D18),
    text: const Color(0xFFEDE6DC),
    textDim: const Color(0xFFA39889),
    primary: const Color(0xFFE07A52),
    onPrimary: const Color(0xFF1F1B16),
    error: const Color(0xFFE8806C),
    extras: AppColors.dark,
  );

  static ThemeData _build({
    required Brightness brightness,
    required Color bg,
    required Color surface,
    required Color text,
    required Color textDim,
    required Color primary,
    required Color onPrimary,
    required Color error,
    required AppColors extras,
  }) {
    final scheme = ColorScheme(
      brightness: brightness,
      primary: primary,
      onPrimary: onPrimary,
      secondary: extras.warning,
      onSecondary: onPrimary,
      error: error,
      onError: onPrimary,
      surface: bg,
      onSurface: text,
      onSurfaceVariant: textDim,
      outline: textDim,
      outlineVariant: extras.hairline,
      surfaceContainerLowest: surface,
      surfaceContainerLow: surface,
      surfaceContainer: surface,
      surfaceContainerHigh: surface,
      surfaceContainerHighest: extras.surface2,
      primaryContainer: extras.surface2,
      onPrimaryContainer: text,
      secondaryContainer: extras.surface2,
      onSecondaryContainer: text,
      tertiary: extras.warning,
      tertiaryContainer: extras.surface2,
      onTertiaryContainer: text,
    );

    final base = ThemeData(
      brightness: brightness,
      useMaterial3: true,
      colorScheme: scheme,
      scaffoldBackgroundColor: bg,
      fontFamily: _sans,
      splashFactory: InkSparkle.splashFactory,
      extensions: [extras],
    );

    final t = base.textTheme.apply(bodyColor: text, displayColor: text);
    final textTheme = t.copyWith(
      headlineMedium: t.headlineMedium?.copyWith(fontWeight: FontWeight.w600),
      headlineSmall: t.headlineSmall?.copyWith(fontWeight: FontWeight.w600),
      titleLarge: t.titleLarge?.copyWith(fontWeight: FontWeight.w600),
      titleMedium: t.titleMedium?.copyWith(fontWeight: FontWeight.w600),
      titleSmall: t.titleSmall?.copyWith(fontWeight: FontWeight.w600),
      labelMedium: t.labelMedium?.copyWith(
        color: textDim,
        fontWeight: FontWeight.w600,
        letterSpacing: 0.4,
      ),
      bodySmall: t.bodySmall?.copyWith(color: textDim),
    );

    final shape16 = RoundedRectangleBorder(
      borderRadius: BorderRadius.circular(16),
    );

    return base.copyWith(
      textTheme: textTheme,
      appBarTheme: AppBarTheme(
        backgroundColor: bg,
        surfaceTintColor: Colors.transparent,
        elevation: 0,
        scrolledUnderElevation: 0,
        centerTitle: false,
        titleTextStyle: textTheme.titleLarge,
        foregroundColor: text,
      ),
      cardTheme: CardThemeData(
        color: surface,
        elevation: 0,
        margin: EdgeInsets.zero,
        surfaceTintColor: Colors.transparent,
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(20),
          side: BorderSide(color: extras.hairline),
        ),
      ),
      filledButtonTheme: FilledButtonThemeData(
        style: FilledButton.styleFrom(
          minimumSize: const Size.fromHeight(52),
          shape: shape16,
          elevation: 0,
          textStyle: textTheme.titleMedium,
        ),
      ),
      outlinedButtonTheme: OutlinedButtonThemeData(
        style: OutlinedButton.styleFrom(
          foregroundColor: text,
          side: BorderSide(color: extras.hairline),
          shape: shape16,
          textStyle: textTheme.titleSmall,
        ),
      ),
      textButtonTheme: TextButtonThemeData(
        style: TextButton.styleFrom(
          foregroundColor: primary,
          textStyle: textTheme.titleSmall,
        ),
      ),
      segmentedButtonTheme: SegmentedButtonThemeData(
        style: SegmentedButton.styleFrom(
          backgroundColor: Colors.transparent,
          selectedBackgroundColor: extras.surface2,
          selectedForegroundColor: text,
          foregroundColor: textDim,
          side: BorderSide(color: extras.hairline),
        ),
      ),
      bottomSheetTheme: BottomSheetThemeData(
        backgroundColor: surface,
        surfaceTintColor: Colors.transparent,
        showDragHandle: true,
        dragHandleColor: extras.hairline,
        shape: const RoundedRectangleBorder(
          borderRadius: BorderRadius.vertical(top: Radius.circular(28)),
        ),
      ),
      dialogTheme: DialogThemeData(
        backgroundColor: surface,
        surfaceTintColor: Colors.transparent,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(24)),
      ),
      snackBarTheme: SnackBarThemeData(
        behavior: SnackBarBehavior.floating,
        backgroundColor: text,
        contentTextStyle: textTheme.bodyMedium?.copyWith(color: bg),
        shape: shape16,
      ),
      dividerTheme: DividerThemeData(color: extras.hairline, thickness: 1),
      inputDecorationTheme: InputDecorationTheme(
        filled: true,
        fillColor: extras.surface2,
        border: OutlineInputBorder(
          borderRadius: BorderRadius.circular(14),
          borderSide: BorderSide.none,
        ),
      ),
      popupMenuTheme: PopupMenuThemeData(
        color: surface,
        surfaceTintColor: Colors.transparent,
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(16),
          side: BorderSide(color: extras.hairline),
        ),
      ),
    );
  }
}
