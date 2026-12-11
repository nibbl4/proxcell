import 'package:flutter/material.dart';

/// Colors that have no counterpart in `ColorScheme`: success, warning, secondary surface, border.
///
/// The palette is warm with a single accent (terracotta). Screens read `context.appColors`
/// instead of hard-coded colors such as `Colors.green`, so the light/dark switch is managed
/// in one place.
@immutable
class AppColors extends ThemeExtension<AppColors> {
  const AppColors({
    required this.success,
    required this.warning,
    required this.surface2,
    required this.hairline,
  });

  final Color success;
  final Color warning;

  /// Secondary surface inside a card, such as the address box or the warning chip background.
  final Color surface2;

  /// Thin 1 px border of the cards.
  final Color hairline;

  static const light = AppColors(
    success: Color(0xFF5E8B4E),
    warning: Color(0xFFB7791F),
    surface2: Color(0xFFEFE9E1),
    hairline: Color(0xFFE4DDD3),
  );

  static const dark = AppColors(
    success: Color(0xFF8DB87A),
    warning: Color(0xFFE0A84A),
    surface2: Color(0xFF2A251F),
    hairline: Color(0xFF352F28),
  );

  @override
  AppColors copyWith({
    Color? success,
    Color? warning,
    Color? surface2,
    Color? hairline,
  }) => AppColors(
    success: success ?? this.success,
    warning: warning ?? this.warning,
    surface2: surface2 ?? this.surface2,
    hairline: hairline ?? this.hairline,
  );

  @override
  AppColors lerp(AppColors? other, double t) {
    if (other == null) return this;
    return AppColors(
      success: Color.lerp(success, other.success, t)!,
      warning: Color.lerp(warning, other.warning, t)!,
      surface2: Color.lerp(surface2, other.surface2, t)!,
      hairline: Color.lerp(hairline, other.hairline, t)!,
    );
  }
}

extension AppColorsContext on BuildContext {
  AppColors get appColors => Theme.of(this).extension<AppColors>()!;
}
