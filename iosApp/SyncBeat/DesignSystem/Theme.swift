import SwiftUI

// Same tokens as the Android design system (docs/DESIGN_SYSTEM.md).
enum SB {
    static let midnight = Color(red: 0.027, green: 0.020, blue: 0.071)
    static let violet = Color(red: 0.486, green: 0.227, blue: 0.929), purple = Color(red: 0.659, green: 0.333, blue: 0.969)
    static let magenta = Color(red: 0.851, green: 0.275, blue: 0.937), cyan = Color(red: 0.133, green: 0.827, blue: 0.933)
    static let ink = Color(red: 0.953, green: 0.941, blue: 1.0), muted = Color(red: 0.655, green: 0.616, blue: 0.796)
    static let good = Color(red: 0.204, green: 0.827, blue: 0.600), warn = Color(red: 0.984, green: 0.749, blue: 0.141), bad = Color(red: 0.984, green: 0.443, blue: 0.522)
    static let brand = LinearGradient(colors: [magenta, violet, Color(red: 0.23, green: 0.51, blue: 0.96)], startPoint: .leading, endPoint: .trailing)
}

struct AuroraBackground: View {
    var body: some View {
        ZStack {
            SB.midnight
            RadialGradient(colors: [Color(red: 0.30, green: 0.11, blue: 0.58).opacity(0.8), .clear], center: .topLeading, startRadius: 0, endRadius: 520)
            RadialGradient(colors: [Color(red: 0.05, green: 0.45, blue: 0.56).opacity(0.6), .clear], center: .trailing, startRadius: 0, endRadius: 420)
            RadialGradient(colors: [Color(red: 0.64, green: 0.11, blue: 0.69).opacity(0.5), .clear], center: .bottomLeading, startRadius: 0, endRadius: 480)
        }.ignoresSafeArea()
    }
}

struct GlassCard<Content: View>: View {
    @ViewBuilder var content: () -> Content
    var body: some View {
        content().padding(18).frame(maxWidth: .infinity, alignment: .leading)
            .background(.ultraThinMaterial.opacity(0.55), in: RoundedRectangle(cornerRadius: 26))
            .overlay(RoundedRectangle(cornerRadius: 26).stroke(Color.white.opacity(0.15), lineWidth: 1))
    }
}

/// Rings pulse with the REAL output level supplied by the audio engine's tap (never a fake animation while playing).
struct PulseRings: View {
    var level: Float; var active: Bool
    var body: some View {
        TimelineView(.animation) { tl in
            Canvas { ctx, size in
                let t = tl.date.timeIntervalSinceReferenceDate / (active ? 3.2 : 6.5)
                let c = CGPoint(x: size.width / 2, y: size.height / 2), r = min(size.width, size.height) / 2
                for i in 0..<4 {
                    let f = (t + Double(i) / 4).truncatingRemainder(dividingBy: 1)
                    let rad = r * (0.34 + 0.66 * f)
                    ctx.stroke(Path(ellipseIn: CGRect(x: c.x - rad, y: c.y - rad, width: rad * 2, height: rad * 2)), with: .color(SB.magenta.opacity((1 - f) * (active ? 0.75 : 0.35))), lineWidth: 2.2 + 3 * (1 - f))
                }
                let core = r * (0.30 + 0.06 * CGFloat(level))
                ctx.fill(Path(ellipseIn: CGRect(x: c.x - core, y: c.y - core, width: core * 2, height: core * 2)), with: .radialGradient(Gradient(colors: [Color(red: 0.96, green: 0.82, blue: 1), SB.magenta, Color(red: 0.36, green: 0.13, blue: 0.71)]), center: CGPoint(x: c.x - core * 0.3, y: c.y - core * 0.4), startRadius: 0, endRadius: core * 1.5))
            }
        }
    }
}
