import AVFoundation
import AVKit
import SStudioCore
import SwiftUI

public struct PlayerView: View {
    @EnvironmentObject private var appState: AppState
    @Environment(\.dismiss) private var dismiss

    @State private var item: LocalPlaybackItem
    @State private var player: AVPlayer?
    @State private var errorMsg: String?
    @State private var speed: Float = 1.0
    @State private var statusObservation: NSKeyValueObservation?

    private let speeds: [Float] = [0.75, 1.0, 1.25, 1.5, 2.0]

    public init(item: LocalPlaybackItem) {
        _item = State(initialValue: item)
    }

    private var hasNextEpisode: Bool {
        item.ep < item.episodes.count
    }

    public var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                ZStack {
                    Color.black
                    if let errorMsg {
                        VStack(spacing: 14) {
                            Image(systemName: "exclamationmark.triangle")
                                .font(.largeTitle)
                                .foregroundStyle(CinemaPalette.accent)
                            Text(errorMsg)
                                .foregroundStyle(.white)
                                .multilineTextAlignment(.center)
                                .padding(.horizontal)
                            HStack(spacing: 12) {
                                Button("重试") {
                                    loadStream(urlString: item.url, headers: item.headers, startSec: item.startPositionSec)
                                }
                                .buttonStyle(.borderedProminent)
                                .tint(CinemaPalette.accent)
                                .foregroundStyle(.black)
                                if hasNextEpisode {
                                    Button(item.title == nil ? "换下一路信号" : "下一集") {
                                        switchToEpisode(index: item.ep)
                                    }
                                    .buttonStyle(.bordered)
                                }
                            }
                        }
                    } else if let player {
                        VideoPlayer(player: player)
                    } else {
                        ProgressView("正在加载视频流…")
                            .tint(.white)
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)

                controlStrip
                if item.episodes.count > 1 {
                    episodeStrip
                }
            }
            .background(Color.black.ignoresSafeArea())
            .navigationTitle(item.epName.map { "\(item.displayTitle) · \($0)" } ?? item.displayTitle)
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭") {
                        saveProgressAndStop()
                        dismiss()
                    }
                }
                if let title = item.title, appState.activeTv != nil {
                    ToolbarItem(placement: .primaryAction) {
                        Button {
                            let posMs = currentPositionMs()
                            saveProgressAndStop()
                            Task {
                                await appState.castToTv(
                                    title: title,
                                    ep: item.ep,
                                    epName: item.epName,
                                    posMs: posMs,
                                    action: "play"
                                )
                            }
                            dismiss()
                        } label: {
                            Label("投到电视", systemImage: "tv")
                        }
                    }
                }
            }
            .onAppear {
                configureAudioSession()
                loadStream(urlString: item.url, headers: item.headers, startSec: item.startPositionSec)
            }
            .onDisappear {
                saveProgressAndStop()
            }
        }
    }

    private var controlStrip: some View {
        HStack(spacing: 10) {
            Menu {
                ForEach(speeds, id: \.self) { sp in
                    Button(String(format: "%.2gx", sp)) {
                        speed = sp
                        if let player, player.rate > 0 {
                            player.rate = sp
                        }
                    }
                }
            } label: {
                Label(speed == 1.0 ? "倍速" : String(format: "%.2gx", speed), systemImage: "speedometer")
                    .font(.caption.weight(.medium))
            }
            .buttonStyle(.bordered)
            .controlSize(.small)

            Spacer()

            if hasNextEpisode {
                Button {
                    switchToEpisode(index: item.ep)
                } label: {
                    Label(item.title == nil ? "换下一信号" : "下一集", systemImage: "forward.end.fill")
                        .font(.caption.weight(.medium))
                }
                .buttonStyle(.bordered)
                .controlSize(.small)
                .tint(CinemaPalette.accent)
            }
        }
        .padding(.horizontal)
        .padding(.vertical, 8)
        .background(CinemaPalette.surface)
    }

    private var episodeStrip: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(Array(item.episodes.enumerated()), id: \.offset) { idx, ep in
                    let active = (idx + 1) == item.ep
                    Button(ep.name) {
                        switchToEpisode(index: idx)
                    }
                    .font(.caption.weight(active ? .semibold : .regular))
                    .padding(.horizontal, 12)
                    .padding(.vertical, 8)
                    .background(active ? CinemaPalette.accent : CinemaPalette.surfaceElevated, in: Capsule())
                    .foregroundStyle(active ? .black : .primary)
                }
            }
            .padding(.horizontal)
            .padding(.vertical, 10)
        }
        .background(CinemaPalette.bg)
    }

    private func switchToEpisode(index idx: Int) {
        guard idx >= 0, idx < item.episodes.count else { return }
        saveCurrentProgress()
        let ep = item.episodes[idx]
        let resolvedUrl: String
        let resolvedHeaders: [String: String]
        if let site = item.site, let flagName = item.flagName {
            let info = appState.cms.play(site: site, flag: flagName, id: ep.url)
            resolvedUrl = info.url
            resolvedHeaders = info.headers
        } else {
            resolvedUrl = ep.url
            resolvedHeaders = item.headers
        }
        item.ep = idx + 1
        item.epName = ep.name
        item.url = resolvedUrl
        item.headers = resolvedHeaders
        item.startPositionSec = 0
        loadStream(urlString: resolvedUrl, headers: resolvedHeaders, startSec: 0)
    }

    private func configureAudioSession() {
        #if os(iOS)
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
        try? AVAudioSession.sharedInstance().setActive(true)
        #endif
    }

    private func loadStream(urlString: String, headers: [String: String], startSec: Int) {
        statusObservation?.invalidate()
        statusObservation = nil
        player?.pause()
        errorMsg = nil
        guard let url = URL(string: urlString) else {
            errorMsg = "播放地址无效：\(urlString)"
            return
        }
        var options: [String: Any] = [:]
        if !headers.isEmpty {
            options["AVURLAssetHTTPHeaderFieldsKey"] = headers
        }
        let asset = AVURLAsset(url: url, options: options.isEmpty ? nil : options)
        let playerItem = AVPlayerItem(asset: asset)
        statusObservation = playerItem.observe(\.status, options: [.new]) { itemObserved, _ in
            if itemObserved.status == .failed {
                let reason = itemObserved.error?.localizedDescription ?? "无法解码或网络异常"
                Task { @MainActor in
                    errorMsg = "播放失败：\(reason)"
                }
            }
        }
        let avPlayer = AVPlayer(playerItem: playerItem)
        if startSec > 5 {
            let target = CMTime(seconds: Double(startSec), preferredTimescale: 600)
            avPlayer.seek(to: target)
        }
        player = avPlayer
        avPlayer.play()
        if speed != 1.0 {
            avPlayer.rate = speed
        }
    }

    private func currentPositionMs() -> Int64 {
        guard let player else { return Int64(item.startPositionSec) * 1000 }
        let sec = CMTimeGetSeconds(player.currentTime())
        guard sec.isFinite && sec > 0 else { return 0 }
        return Int64(sec * 1000)
    }

    private func saveCurrentProgress() {
        guard let player, let currentItem = player.currentItem else { return }
        let pos = CMTimeGetSeconds(player.currentTime())
        let dur = CMTimeGetSeconds(currentItem.duration)
        if pos.isFinite, dur.isFinite, dur > 0 {
            appState.recordLocalProgress(
                title: item.title,
                titleId: item.titleId,
                ep: item.ep,
                epName: item.epName,
                positionSec: Int(pos),
                durationSec: Int(dur)
            )
        }
    }

    private func saveProgressAndStop() {
        statusObservation?.invalidate()
        statusObservation = nil
        saveCurrentProgress()
        player?.pause()
        player = nil
    }
}
