import AVKit
import SStudioCore
import SwiftUI

public struct PlayerView: View {
    @EnvironmentObject private var appState: AppState
    @Environment(\.dismiss) private var dismiss

    @State private var item: LocalPlaybackItem
    @State private var player: AVPlayer?
    @State private var errorMsg: String?

    public init(item: LocalPlaybackItem) {
        _item = State(initialValue: item)
    }

    public var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                ZStack {
                    Color.black
                    if let player {
                        VideoPlayer(player: player)
                    } else if let errorMsg {
                        VStack(spacing: 12) {
                            Image(systemName: "exclamationmark.triangle")
                                .font(.largeTitle)
                                .foregroundStyle(.orange)
                            Text(errorMsg)
                                .foregroundStyle(.white)
                                .multilineTextAlignment(.center)
                                .padding(.horizontal)
                        }
                    } else {
                        ProgressView("正在加载视频流…")
                            .tint(.white)
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)

                if item.episodes.count > 1 {
                    episodeStrip
                }
            }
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
                loadStream(urlString: item.url, startSec: item.startPositionSec)
            }
            .onDisappear {
                saveProgressAndStop()
            }
        }
    }

    private var episodeStrip: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(Array(item.episodes.enumerated()), id: \.offset) { idx, ep in
                    let active = (idx + 1) == item.ep
                    Button(ep.name) {
                        saveCurrentProgress()
                        item.ep = idx + 1
                        item.epName = ep.name
                        item.url = ep.url
                        item.startPositionSec = 0
                        loadStream(urlString: ep.url, startSec: 0)
                    }
                    .font(.caption.weight(active ? .semibold : .regular))
                    .padding(.horizontal, 12)
                    .padding(.vertical, 8)
                    .background(active ? Color.orange : Color.secondary.opacity(0.2), in: Capsule())
                    .foregroundStyle(active ? .white : .primary)
                }
            }
            .padding(.horizontal)
            .padding(.vertical, 10)
        }
        .background(.ultraThinMaterial)
    }

    private func loadStream(urlString: String, startSec: Int) {
        player?.pause()
        errorMsg = nil
        guard let url = URL(string: urlString) else {
            errorMsg = "播放地址无效：\(urlString)"
            return
        }
        var options: [String: Any] = [:]
        if !item.headers.isEmpty {
            options["AVURLAssetHTTPHeaderFieldsKey"] = item.headers
        }
        let asset = AVURLAsset(url: url, options: options.isEmpty ? nil : options)
        let playerItem = AVPlayerItem(asset: asset)
        let avPlayer = AVPlayer(playerItem: playerItem)
        if startSec > 5 {
            let target = CMTime(seconds: Double(startSec), preferredTimescale: 600)
            avPlayer.seek(to: target)
        }
        player = avPlayer
        avPlayer.play()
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
        saveCurrentProgress()
        player?.pause()
        player = nil
    }
}
