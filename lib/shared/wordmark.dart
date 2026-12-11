import 'package:flutter/material.dart';

/// "Proxcell" with a terracotta P and the logo's green dot as the full stop.
///
/// The dot is drawn as a real circle instead of the font's "." glyph, whose square shape
/// does not match the logo's round dot.
class Wordmark extends StatelessWidget {
  const Wordmark({
    super.key,
    required this.fontSize,
    required this.dotColor,
    this.color,
    this.fontFamily,
  });

  final double fontSize;

  /// Color of the letters after the P; inherited from the surrounding text when null.
  final Color? color;
  final Color dotColor;
  final String? fontFamily;

  static const pColor = Color(0xFFE07A52);

  @override
  Widget build(BuildContext context) {
    final d = fontSize * 0.17;
    return Text.rich(
      TextSpan(
        children: [
          const TextSpan(
            text: 'P',
            style: TextStyle(color: pColor),
          ),
          const TextSpan(text: 'roxcell'),
          WidgetSpan(
            alignment: PlaceholderAlignment.baseline,
            baseline: TextBaseline.alphabetic,
            child: Padding(
              padding: EdgeInsets.only(left: fontSize * 0.05),
              child: Container(
                width: d,
                height: d,
                decoration: BoxDecoration(
                  color: dotColor,
                  shape: BoxShape.circle,
                ),
              ),
            ),
          ),
        ],
      ),
      textAlign: TextAlign.center,
      style: TextStyle(
        color: color,
        fontFamily: fontFamily,
        fontSize: fontSize,
        fontWeight: FontWeight.w800,
        letterSpacing: -fontSize * 0.034,
        height: 1.2,
        decoration: TextDecoration.none,
      ),
    );
  }
}
