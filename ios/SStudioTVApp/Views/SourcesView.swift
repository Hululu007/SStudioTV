import SStudioCore
import SwiftUI

// MARK: - Local iPhone TVBox Sources Manager

public struct SourcesView: View {
    @EnvironmentObject private var appState: AppState
    @State private var urlInput = ""
    @State private var nameInput = ""
    @State private var adding = false
    @State private var errorMsg: String?

    public init() {}

    public var body: some View {
        List {
            Section("添加本机片源 (TVBox / 多仓)") {
                TextField("配置地址 (支持明文 / Base64 / 2423 AES)", text: $urlInput)
                    #if os(iOS)
                    .textInputAutocapitalization(.never)
                    .keyboardType(.URL)
                    #endif
                TextField("名称（可选）", text: $nameInput)
                if let errorMsg {
                    Text(errorMsg).font(.caption).foregroundStyle(.red)
                }
                Button(adding ? "正在解析…" : "添加片源") {
                    Task { await addSource() }
                }
                .disabled(adding || urlInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }

            if let cfg = appState.currentConfig {
                let cmsCount = cfg.sites.filter { $0.kind.supportedOnIOS }.count
                let jarCount = cfg.sites.filter { $0.kind == .jar }.count
                Section("当前配置概览") {
                    LabeledContent("可在本机直链播放的 CMS 站点", value: "\(cmsCount)")
                    LabeledContent("电视端专用 JAR 插件站", value: "\(jarCount)")
                    LabeledContent("直播源数量", value: "\(cfg.lives.count)")
                }
            }

            Section("已保存本机片源 (\(appState.localSources.count))") {
                if appState.localSources.isEmpty {
                    Text("尚未添加本机片源。添加后可在本机观看 CMS 直链影视与直播。")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                } else {
                    ForEach(appState.localSources) { entry in
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(entry.name).font(.subheadline.weight(.medium))
                                Text(entry.url).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                            }
                            Spacer()
                            if appState.currentLocalSourceUrl == entry.url {
                                Image(systemName: "checkmark.circle.fill")
                                    .foregroundStyle(.orange)
                            } else {
                                Button("使用") {
                                    appState.selectLocalSource(entry)
                                }
                                .buttonStyle(.bordered)
                                .controlSize(.mini)
                            }
                        }
                        .swipeActions {
                            Button("删除", role: .destructive) {
                                appState.removeLocalSource(entry)
                            }
                        }
                    }
                }
            }
        }
        .navigationTitle("本机片源")
        .task {
            await appState.loadCurrentConfig()
        }
    }

    private func addSource() async {
        adding = true
        errorMsg = nil
        defer { adding = false }
        do {
            try await appState.addLocalSource(name: nameInput.isEmpty ? nil : nameInput, rawUrl: urlInput)
            urlInput = ""
            nameInput = ""
        } catch {
            errorMsg = error.localizedDescription
        }
    }
}

// MARK: - Live TV Tab

public struct LiveView: View {
    @EnvironmentObject private var appState: AppState
    @State private var selectedGroupIndex = 0

    public init() {}

    public var body: some View {
        Group {
            if appState.loadingLive && appState.liveGroups.isEmpty {
                ProgressView("正在加载直播频道…")
            } else if let err = appState.liveError, appState.liveGroups.isEmpty {
                VStack(spacing: 12) {
                    Text(err)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal)
                    NavigationLink("管理本机片源") {
                        SourcesView()
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(.orange)
                }
            } else {
                VStack(spacing: 0) {
                    if let lives = appState.currentConfig?.lives, lives.count > 1 {
                        Picker("直播源", selection: $appState.selectedLiveSourceIndex) {
                            ForEach(Array(lives.enumerated()), id: \.offset) { idx, src in
                                Text(src.name).tag(idx)
                            }
                        }
                        .pickerStyle(.segmented)
                        .padding(.horizontal)
                        .padding(.vertical, 8)
                        .onChange(of: appState.selectedLiveSourceIndex) { _ in
                            selectedGroupIndex = 0
                            Task { await appState.loadLiveChannels(force: true) }
                        }
                    }

                    if !appState.liveGroups.isEmpty {
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 8) {
                                ForEach(Array(appState.liveGroups.enumerated()), id: \.offset) { idx, group in
                                    let active = idx == selectedGroupIndex
                                    Button(group.name) {
                                        selectedGroupIndex = idx
                                    }
                                    .font(.caption.weight(active ? .semibold : .regular))
                                    .padding(.horizontal, 12)
                                    .padding(.vertical, 6)
                                    .background(active ? Color.orange : Color.secondary.opacity(0.15), in: Capsule())
                                    .foregroundStyle(active ? .white : .primary)
                                }
                            }
                            .padding(.horizontal)
                            .padding(.vertical, 8)
                        }

                        let safeIdx = min(selectedGroupIndex, appState.liveGroups.count - 1)
                        let channels = appState.liveGroups[safeIdx].channels
                        List(channels) { channel in
                            Button {
                                playChannel(channel)
                            } label: {
                                HStack {
                                    Text(channel.name).foregroundStyle(.primary)
                                    Spacer()
                                    if channel.urls.count > 1 {
                                        Text("\(channel.urls.count) 路信号")
                                            .font(.caption)
                                            .foregroundStyle(.secondary)
                                    }
                                    Image(systemName: "play.circle.fill")
                                        .foregroundStyle(.orange)
                                }
                            }
                        }
                    }
                }
            }
        }
        .background(CinemaPalette.bg.ignoresSafeArea())
        .navigationTitle("直播")
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button {
                    Task { await appState.loadLiveChannels(force: true) }
                } label: {
                    Image(systemName: "arrow.clockwise")
                }
            }
        }
        .task {
            await appState.loadLiveChannels()
        }
    }

    private func playChannel(_ channel: Channel) {
        guard let firstUrl = channel.urls.first else { return }
        let headers: [String: String]
        if let lives = appState.currentConfig?.lives,
           appState.selectedLiveSourceIndex < lives.count {
            headers = lives[appState.selectedLiveSourceIndex].effectiveHeaders
        } else {
            headers = [:]
        }
        let episodes = channel.urls.enumerated().map { idx, u in
            Episode(name: "信号 \(idx + 1)", url: u)
        }
        appState.activePlayback = LocalPlaybackItem(
            title: nil,
            titleId: "live:\(channel.name)",
            displayTitle: channel.name,
            ep: 1,
            epName: "直播",
            url: firstUrl,
            headers: headers,
            episodes: episodes,
            startPositionSec: 0
        )
    }
}
