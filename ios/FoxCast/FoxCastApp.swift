import SwiftUI

@main
struct FoxCastApp: App {
    @StateObject private var model = AppModel()
    @StateObject private var playlists = PlaylistStore()
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            RootView()
                .environmentObject(model)
                .environmentObject(playlists)
                .preferredColorScheme(.dark)
                .tint(.orange)
                .task { await playlists.refreshAll() }
                .onChange(of: phase) { new in
                    if new == .active { model.server.start() }
                }
        }
    }
}
