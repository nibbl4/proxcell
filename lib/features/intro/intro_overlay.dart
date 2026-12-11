import 'dart:math' as math;
import 'dart:ui' show PathMetric;

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

/// Cold-start intro: the logo settles in, a green line leaves its dot, runs one full lap
/// around the logo and drops into the wordmark, which appears on impact; then the overlay
/// fades away onto the control screen. Pure Flutter animation: no packages, no native code.
///
/// The system splash (Android 12+) is configured with no icon and this screen's background,
/// so this is the only visible opening. Tapping skips it. The app root shows it once per
/// process start.
class IntroOverlay extends StatefulWidget {
  const IntroOverlay({super.key, required this.onFinished});

  final VoidCallback onFinished;

  @override
  State<IntroOverlay> createState() => _IntroOverlayState();
}

class _IntroOverlayState extends State<IntroOverlay>
    with TickerProviderStateMixin {
  static const _bg = Color(0xFF16130D);

  /// Side of the (square) logo image. The mark itself fills its middle ~48 %.
  static const _logo = 270.0;

  /// Top of the wordmark, inside the image's empty bottom margin.
  static const _wordTop = _logo * 0.93;
  static const _height = _wordTop + 48;

  late final AnimationController _play = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 1900),
  );
  late final AnimationController _out = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 320),
  );
  bool _leaving = false;

  @override
  void initState() {
    super.initState();
    _play.forward().whenComplete(() async {
      await Future<void>.delayed(const Duration(milliseconds: 150));
      _leave();
    });
  }

  void _leave() {
    if (_leaving || !mounted) return;
    _leaving = true;
    _out.forward().whenComplete(() {
      if (mounted) widget.onFinished();
    });
  }

  @override
  void dispose() {
    _play.dispose();
    _out.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return AnnotatedRegion<SystemUiOverlayStyle>(
      value: const SystemUiOverlayStyle(
        statusBarColor: Colors.transparent,
        systemNavigationBarColor: Colors.transparent,
        statusBarIconBrightness: Brightness.light,
        systemNavigationBarIconBrightness: Brightness.light,
      ),
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: _leave,
        child: AnimatedBuilder(
          animation: Listenable.merge([_play, _out]),
          builder: (context, _) {
            final v = _play.value;
            final logoIn = _span(v, 0.0, 0.18, Curves.easeOutCubic);
            final wordIn = _span(v, _Orbit.impact, 0.92);
            return Opacity(
              opacity: 1 - Curves.easeIn.transform(_out.value),
              child: ColoredBox(
                color: _bg,
                child: Center(
                  child: SizedBox(
                    width: _logo,
                    height: _height,
                    child: CustomPaint(
                      foregroundPainter: _OrbitPainter(
                        progress: v,
                        logoSide: _logo,
                        wordTop: _wordTop,
                      ),
                      child: Stack(
                        children: [
                          Positioned(
                            left: 0,
                            top: 0,
                            width: _logo,
                            height: _logo,
                            child: Opacity(
                              opacity: logoIn,
                              child: Transform.scale(
                                scale: 0.94 + 0.06 * logoIn,
                                child: Image.asset(
                                  'assets/brand/logo.png',
                                  filterQuality: FilterQuality.high,
                                ),
                              ),
                            ),
                          ),
                          Positioned(
                            left: 0,
                            right: 0,
                            top: _wordTop,
                            child: Opacity(
                              opacity: wordIn,
                              child: Transform.scale(
                                // A short knock from the line's impact.
                                scale: 0.86 + 0.14 * Curves.easeOutBack.transform(wordIn),
                                child: const _Wordmark(),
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
          },
        ),
      ),
    );
  }
}

double _span(double v, double from, double to, [Curve c = Curves.linear]) =>
    c.transform(((v - from) / (to - from)).clamp(0.0, 1.0));

class _Wordmark extends StatelessWidget {
  const _Wordmark();

  @override
  Widget build(BuildContext context) => const Text.rich(
    TextSpan(
      children: [
        TextSpan(text: 'P', style: TextStyle(color: Color(0xFFE07A52))),
        TextSpan(text: 'roxcell'),
        TextSpan(text: '.', style: TextStyle(color: Color(0xFF8DB87A))),
      ],
    ),
    textAlign: TextAlign.center,
    style: TextStyle(
      color: Color(0xFFEDE6DC),
      fontFamily: 'Manrope',
      fontSize: 30,
      fontWeight: FontWeight.w800,
      letterSpacing: -1.0,
      height: 1.2,
      decoration: TextDecoration.none,
    ),
  );
}

/// Timeline of the line, as fractions of the whole intro.
abstract final class _Orbit {
  static const start = 0.16; // the line leaves the dot
  static const impact = 0.76; // its head reaches the wordmark
  static const gone = 0.86; // its tail has followed it in
}

/// The green line: dot -> one lap around the logo -> down into the wordmark.
class _OrbitPainter extends CustomPainter {
  _OrbitPainter({
    required this.progress,
    required this.logoSide,
    required this.wordTop,
  });

  final double progress;
  final double logoSide;
  final double wordTop;

  // Green dot of the logo, as fractions of the image.
  static const _dot = Offset(0.5845, 0.7055);
  static const _green = Color(0xFF8DB87A);

  PathMetric _route() {
    final s = logoSide;
    final c = Offset(s / 2, s / 2); // the mark is centered in its image
    final r = s * 0.37; // clears the mark's corners
    final d = Offset(_dot.dx * s, _dot.dy * s);
    final hit = Offset(s / 2, wordTop + 6);

    final a0 = math.atan2(d.dy - c.dy, d.dx - c.dx);
    const aEnd = math.pi / 3; // leave the lap a little right of the bottom
    final p0 = c + Offset(math.cos(a0), math.sin(a0)) * r;
    final pEnd = c + Offset(math.cos(aEnd), math.sin(aEnd)) * r;
    // Clockwise tangent at angle a (screen coordinates, y down).
    Offset tangent(double a) => Offset(-math.sin(a), math.cos(a));

    final k = r * 0.35;
    final path = Path()
      ..moveTo(d.dx, d.dy)
      ..cubicTo(
        d.dx + (p0.dx - d.dx) * 0.5,
        d.dy + (p0.dy - d.dy) * 0.5,
        p0.dx - tangent(a0).dx * k,
        p0.dy - tangent(a0).dy * k,
        p0.dx,
        p0.dy,
      )
      ..arcTo(
        Rect.fromCircle(center: c, radius: r),
        a0,
        2 * math.pi - (a0 - aEnd),
        false,
      )
      ..cubicTo(
        pEnd.dx + tangent(aEnd).dx * k,
        pEnd.dy + tangent(aEnd).dy * k,
        hit.dx,
        hit.dy - k,
        hit.dx,
        hit.dy,
      );
    return path.computeMetrics().first;
  }

  @override
  void paint(Canvas canvas, Size size) {
    final v = progress;
    if (v <= _Orbit.start) return;
    final route = _route();
    final len = route.length;

    final head = _span(v, _Orbit.start, _Orbit.impact, Curves.easeInOutCubic) * len;
    final trail = len * 0.22;
    final tail = v < _Orbit.impact
        ? math.max(0.0, head - trail)
        : len - trail * (1 - _span(v, _Orbit.impact, _Orbit.gone, Curves.easeIn));

    if (head - tail > 0.5) {
      final seg = route.extractPath(tail, head);
      final from = route.getTangentForOffset(tail)!.position;
      final to = route.getTangentForOffset(head)!.position;
      final shader = LinearGradient(
        colors: [_green.withValues(alpha: 0), _green],
      ).createShader(Rect.fromPoints(from, to));
      // Soft glow under a crisp line.
      canvas.drawPath(
        seg,
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = 8
          ..strokeCap = StrokeCap.round
          ..color = _green.withValues(alpha: 0.18)
          ..maskFilter = const MaskFilter.blur(BlurStyle.normal, 6),
      );
      canvas.drawPath(
        seg,
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = 3.2
          ..strokeCap = StrokeCap.round
          ..shader = shader,
      );
      if (v < _Orbit.impact) {
        canvas.drawCircle(to, 3.6, Paint()..color = _green);
      }
    }

    // Impact: one quick, symmetric flash where the line meets the wordmark.
    final flash = _span(v, _Orbit.impact, _Orbit.impact + 0.12);
    if (flash > 0 && flash < 1) {
      final at = route.getTangentForOffset(len)!.position;
      canvas.drawCircle(
        at,
        4 + 26 * Curves.easeOutCubic.transform(flash),
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = 2 * (1 - flash)
          ..color = _green.withValues(alpha: 0.5 * (1 - flash)),
      );
    }
  }

  @override
  bool shouldRepaint(_OrbitPainter old) => old.progress != progress;
}
