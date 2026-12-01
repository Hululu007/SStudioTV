import SStudioCore
import SwiftUI

@main
public struct SStudioTVApp: App {
    @StateObject private var appState = AppState()

    public init() {}

    public var body: some Scene {
        WindowGroup {
            MainTabShell()
                .environmentObject(appState)
                .preferredColorScheme(.dark)
                .task {
                    appState.startDiscovery()
                    await appState.loadHome()
                    await appState.refreshTvStatus()
                }
        }
    }
}

private struct MainTabShell: View {
    @EnvironmentObject private var appState: AppState
    @State private var selectedTab = 0

    var body: some View {
        ZStack(alignment: .bottom) {
            TabView(selection: $selectedTab) {
                NavigationStack {
                    HomeView()
                }
                .tabItem {
                    Label("首页", systemImage: "house.fill")
                }
                .tag(0)

                NavigationStack {
                    DiscoverView()
                }
                .tabItem {
                    Label("找片", systemImage: "magnifyingglass")
                }
                .tag(1)

                NavigationStack {
                    LiveView()
                }
                .tabItem {
                    Label("直播", systemImage: "tv")
                }
                .tag(2)

                NavigationStack {
                    WishView()
                }
                .tabItem {
                    Label("想看", systemImage: "bookmark.fill")
                }
                .tag(3)

                NavigationStack {
                    TvRemoteView()
                }
                .tabItem {
                    Label("电视", systemImage: "appletvremote.gen4.fill")
                }
                .tag(4)
            }
            .tint(CinemaPalette.accent)

            if let toast = appState.toastMessage {
                Text(toast)
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 10)
                    .background(CinemaPalette.surfaceElevated.opacity(0.96), in: Capsule())
                    .overlay(Capsule().stroke(Color.white.opacity(0.12), lineWidth: 1))
                    .padding(.bottom, 64)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
                    .animation(.easeInOut(duration: 0.2), value: toast)
            }
        }
        .background(CinemaPalette.bg.ignoresSafeArea())
        #if os(iOS)
        .fullScreenCover(item: $appState.activePlayback) { item in
            PlayerView(item: item)
                .environmentObject(appState)
                .preferredColorScheme(.dark)
        }
        #else
        .sheet(item: $appState.activePlayback) { item in
            PlayerView(item: item)
                .environmentObject(appState)
                .preferredColorScheme(.dark)
                .frame(minWidth: 720, minHeight: 460)
        }
        #endif
    }
}
