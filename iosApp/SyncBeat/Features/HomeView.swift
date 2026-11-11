import SwiftUI

struct HomeView: View {
    @State var level: Float = 0; @State var playing = false
    var body: some View {
        ZStack {
            AuroraBackground()
            ScrollView {
                VStack(spacing: 20) {
                    PulseRings(level: level, active: playing).frame(width: 250, height: 250).padding(.top, 20)
                    Text("One room.\nOne beat.").font(.system(size: 44, weight: .black)).tracking(-1.5).multilineTextAlignment(.center).foregroundStyle(SB.ink)
                    Text("Create a room, connect phones, and play the same music together.").font(.callout).foregroundStyle(SB.muted).multilineTextAlignment(.center)
                    Button { } label: { Label("Create a room", systemImage: "plus").font(.headline).frame(maxWidth: .infinity).padding(.vertical, 18).background(SB.brand, in: Capsule()).foregroundStyle(.white) }
                    Button { } label: { Label("Join a room", systemImage: "link").font(.headline).frame(maxWidth: .infinity).padding(.vertical, 18).overlay(Capsule().stroke(Color.white.opacity(0.3))).foregroundStyle(SB.ink) }
                    GlassCard { Text("Nearby rooms appear here when found via Bonjour.").foregroundStyle(SB.muted) }
                }.padding(.horizontal, 20)
            }
        }
    }
}

@main struct SyncBeatApp: App {
    var body: some Scene { WindowGroup { TabView {
        HomeView().tabItem { Label("Home", systemImage: "house.fill") }
        Text("Rooms").tabItem { Label("Rooms", systemImage: "person.3.fill") }
        Text("Music").tabItem { Label("Music", systemImage: "music.note.list") }
        Text("Devices").tabItem { Label("Devices", systemImage: "iphone.and.laptopcomputer") }
        Text("Profile").tabItem { Label("Profile", systemImage: "person.fill") }
    }.tint(SB.magenta).preferredColorScheme(.dark) } }
}
