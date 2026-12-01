import SStudioCore
import SwiftUI

public struct DetailView: View {
    @EnvironmentObject private var appState: AppState
    @State private var title: Title
    @State private var hits: [SiteSearchHit] = []
    @State private var searchingStreams = false
    @State private var selectedHitId: String?
    @State private var selectedFlagIndex: Int = 0

    public init(title: Title) {
        _title = State(initialValue: title)
    }

    private var savedProgress: SStudioCore.Progress? {
        appState.store.progress[title.id]
    }

    private var activeHit: SiteSearchHit? {
        hits.first(where: { $0.id == (selectedHitId ?? hits.first?.id) })
    }

    private var activeFlag: PlayFlag? {
        guard let flags = activeHit?.vod.flags, !flags.isEmpty else { return nil }
        return flags[min(max(selectedFlagIndex, 0), flags.count - 1)]
    }

    public var body: some View {
        ScrollView {
            ZStack(alignment: .top) {
                // Soft cinema backdrop matching Android PhoneDetail
                if let poster = title.poster {
                    DoubanPosterView(urlString: poster, width: 420, height: 260)
                        .frame(maxWidth: .infinity)
                        .blur(radius: 28)
                        .opacity(0.26)
                        .mask(
                            LinearGradient(
                                colors: [.black, .black.opacity(0.4), .clear],
                                startPoint: .top,
                                endPoint: .bottom
                            )
                        )
                        .allowsHitTesting(false)
                }

                VStack(alignment: .leading, spacing: 20) {
                    headerSection
                    actionBar

                    if !title.desc.isEmpty {
                        VStack(alignment: .leading, spacing: 6) {
                            Text("简介")
                                .font(.headline)
                            Text(title.desc)
                                .font(.subheadline)
                                .foregroundStyle(.secondary)
                        }
                    }

                    if !title.director.isEmpty || !title.cast.isEmpty {
                        VStack(alignment: .leading, spacing: 4) {
                            if !title.director.isEmpty {
                                Text("导演：\(title.director)")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                            if !title.cast.isEmpty {
                                Text("主演：\(title.cast.joined(separator: " / "))")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                        }
                    }

                    Divider()
                    localCmsSection
                }
                .padding()
            }
        }
        .background(CinemaPalette.bg.ignoresSafeArea())
        .navigationTitle(title.name)
        #if os(iOS)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .task {
            let loaded = await appState.loadDetail(for: title)
            title = loaded
            await searchLocalStreams()
        }
    }

    private var headerSection: some View {
        HStack(alignment: .top, spacing: 16) {
            DoubanPosterView(urlString: title.poster, width: 120, height: 174)

            VStack(alignment: .leading, spacing: 8) {
                Text(title.name)
                    .font(.title2.bold())
                if !title.origName.isEmpty {
                    Text(title.origName)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                if let score = title.scoreText {
                    HStack(spacing: 6) {
                        Label(score, systemImage: "star.fill")
                            .font(.subheadline.bold())
                            .foregroundStyle(.orange)
                        if title.ratingCount > 0 {
                            Text("\(title.ratingCount) 人评价")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    }
                }
                Text(title.summary)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                if !title.region.isEmpty || !title.genres.isEmpty {
                    Text(([title.region] + title.genres).filter { !$0.isEmpty }.joined(separator: " · "))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                if let progress = savedProgress {
                    Text("上次看到：第 \(progress.ep) 集 · \(formatSeconds(progress.positionSec))")
                        .font(.caption.weight(.medium))
                        .foregroundStyle(.orange)
                }
            }
        }
    }

    private var actionBar: some View {
        VStack(spacing: 10) {
            HStack(spacing: 10) {
                if let hit = activeHit, let flag = activeFlag, !flag.episodes.isEmpty {
                    let targetIdx = min(max((savedProgress?.ep ?? 1) - 1, 0), flag.episodes.count - 1)
                    Button {
                        playLocally(hit: hit, flag: flag, epIndex: targetIdx)
                    } label: {
                        Label(
                            savedProgress != nil ? "继续本机播 · 第 \(targetIdx + 1) 集" : "本机播放",
                            systemImage: "play.fill"
                        )
                        .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(CinemaPalette.accent)
                    .foregroundStyle(.black)
                }

                Button {
                    let ep = savedProgress?.ep ?? 1
                    let epName = savedProgress?.epName
                    let posMs = savedProgress.map { $0.finishedEp ? Int64(-1) : Int64($0.positionSec) * 1000 } ?? -1
                    Task {
                        await appState.castToTv(title: title, ep: ep, epName: epName, posMs: posMs, action: "play")
                    }
                } label: {
                    Label("投电视播放", systemImage: "tv.and.hifispeaker.fill")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .tint(activeFlag == nil ? CinemaPalette.accent : CinemaPalette.surfaceElevated)
                .foregroundStyle(activeFlag == nil ? .black : .white)
            }

            HStack(spacing: 10) {
                Button {
                    appState.toggleWish(title)
                } label: {
                    Label(appState.isWished(title.id) ? "已加入想看" : "加入想看",
                          systemImage: appState.isWished(title.id) ? "bookmark.fill" : "bookmark")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.bordered)
                .tint(appState.isWished(title.id) ? CinemaPalette.accent : .secondary)
            }
        }
    }

    private var localCmsSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text("本机直链片源 (CMS)")
                    .font(.headline)
                Spacer()
                if searchingStreams {
                    ProgressView().controlSize(.small)
                } else {
                    Button("重新搜源") {
                        Task { await searchLocalStreams() }
                    }
                    .font(.caption)
                }
            }

            if appState.currentLocalSourceUrl == nil {
                Text("未配置本机片源。可直接使用上方「投电视播放」，或前往「电视 → 本地片源」添加含 Apple CMS 站点的 TVBox 配置以在 iPhone 上直接播放。")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            } else if searchingStreams && hits.isEmpty {
                Text("正在从本地 CMS 站点检索直链…")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            } else if hits.isEmpty {
                Text("本地 CMS 站点暂未搜到直链资源，可点击上方「投电视播放」利用电视端全插件播放。")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            } else {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(hits) { hit in
                            let active = (selectedHitId ?? hits.first?.id) == hit.id
                            Button("\(hit.site.name) · \(hit.vod.remarks.isEmpty ? hit.vod.name : hit.vod.remarks)") {
                                selectedHitId = hit.id
                                selectedFlagIndex = 0
                            }
                            .font(.caption.weight(active ? .semibold : .regular))
                            .padding(.horizontal, 10)
                            .padding(.vertical, 6)
                            .background(active ? CinemaPalette.accent : CinemaPalette.surface, in: Capsule())
                            .foregroundStyle(active ? .black : .primary)
                        }
                    }
                }

                if let activeHit, activeHit.vod.flags.count > 1 {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            ForEach(Array(activeHit.vod.flags.enumerated()), id: \.offset) { idx, fl in
                                let active = idx == min(selectedFlagIndex, activeHit.vod.flags.count - 1)
                                Button("\(fl.name) (\(fl.episodes.count))") {
                                    selectedFlagIndex = idx
                                }
                                .font(.caption2.weight(active ? .semibold : .regular))
                                .padding(.horizontal, 10)
                                .padding(.vertical, 5)
                                .background(active ? CinemaPalette.accent.opacity(0.24) : CinemaPalette.surface, in: Capsule())
                                .overlay(Capsule().stroke(active ? CinemaPalette.accent : Color.clear, lineWidth: 1))
                                .foregroundStyle(active ? CinemaPalette.accent : .secondary)
                            }
                        }
                    }
                }

                if let activeHit, let flag = activeFlag {
                    let cols = [GridItem(.adaptive(minimum: 84), spacing: 8)]
                    LazyVGrid(columns: cols, spacing: 8) {
                        ForEach(Array(flag.episodes.enumerated()), id: \.offset) { idx, ep in
                            let isWatched = savedProgress?.ep == idx + 1
                            Button {
                                playLocally(hit: activeHit, flag: flag, epIndex: idx)
                            } label: {
                                Text(ep.name)
                                    .font(.caption.weight(isWatched ? .semibold : .regular))
                                    .lineLimit(1)
                                    .frame(maxWidth: .infinity)
                                    .padding(.vertical, 8)
                            }
                            .buttonStyle(.bordered)
                            .tint(isWatched ? CinemaPalette.accent : .secondary)
                        }
                    }
                }
            }
        }
    }

    private func searchLocalStreams() async {
        searchingStreams = true
        defer { searchingStreams = false }
        let found = await appState.searchLocalCmsStreams(for: title.name)
        hits = found
        if selectedHitId == nil {
            selectedHitId = found.first?.id
            selectedFlagIndex = 0
        }
    }

    private func playLocally(hit: SiteSearchHit, flag: PlayFlag, epIndex: Int) {
        let ep = flag.episodes[epIndex]
        let playInfo = appState.cms.play(site: hit.site, flag: flag.name, id: ep.url)
        let resumeSec = (savedProgress?.ep == epIndex + 1 && savedProgress?.finishedEp == false) ? (savedProgress?.positionSec ?? 0) : 0
        appState.activePlayback = LocalPlaybackItem(
            title: title,
            titleId: title.id,
            displayTitle: title.name,
            ep: epIndex + 1,
            epName: ep.name,
            url: playInfo.url,
            headers: playInfo.headers,
            episodes: flag.episodes,
            startPositionSec: resumeSec,
            site: hit.site,
            flagName: flag.name
        )
    }

    private func formatSeconds(_ sec: Int) -> String {
        let m = max(sec, 0) / 60
        let s = max(sec, 0) % 60
        return String(format: "%02d:%02d", m, s)
    }
}
