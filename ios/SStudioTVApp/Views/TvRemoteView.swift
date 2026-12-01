import SStudioCore
import SwiftUI

public struct TvRemoteView: View {
    @EnvironmentObject private var appState: AppState
    @Environment(\.scenePhase) private var scenePhase

    @State private var addressInput = ""
    @State private var codeInput = ""
    @State private var pairError: String?
    @State private var pairing = false
    @State private var showScanner = false

    @State private var remoteSearchQuery = ""
    @State private var newTvSourceUrl = ""
    @State private var newTvSourceName = ""
    @State private var addingTvSource = false

    @State private var draggingSeek = false
    @State private var seekFraction: Double = 0
    @State private var pendingSeekMs: Int64?
    @State private var pendingSeekBaselineMs: Int64?
    @State private var pendingSeekTask: Task<Void, Never>?
    @State private var showEpisodesSheet = false
    @State private var showLinesSheet = false

    private let speeds: [Float] = [0.75, 1.0, 1.25, 1.5, 2.0]

    public init() {}

    public var body: some View {
        List {
            if let tv = appState.activeTv {
                nowPlayingSection(tv: tv)
                remoteControlsSection
                syncSection
                tvSourcesSection
            }

            pairedTvsSection
            bonjourSection
            manualPairSection

            Section("本机设置 (B-Tier)") {
                NavigationLink {
                    SourcesView()
                } label: {
                    HStack {
                        Label("本机片源管理 (CMS / 直播)", systemImage: "antenna.radiowaves.left.and.right")
                        Spacer()
                        Text("\(appState.localSources.count) 个")
                            .foregroundStyle(.secondary)
                    }
                }
            }
        }
        .navigationTitle("电视遥控与设置")
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button {
                    showScanner = true
                } label: {
                    Label("扫码配对", systemImage: "qrcode.viewfinder")
                }
            }
        }
        .sheet(isPresented: $showScanner) {
            NavigationStack {
                QrScannerView { scanned in
                    showScanner = false
                    Task { await handleScannedQr(scanned) }
                }
                .navigationTitle("扫描电视配对码")
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("取消") { showScanner = false }
                    }
                }
            }
        }
        .sheet(isPresented: $showEpisodesSheet) {
            if let pb = appState.tvStatus?.playback {
                episodesSheet(pb: pb)
            }
        }
        .sheet(isPresented: $showLinesSheet) {
            if let pb = appState.tvStatus?.playback {
                linesSheet(pb: pb)
            }
        }
        .task(id: scenePhase) {
            guard scenePhase == .active else { return }
            await appState.refreshTvStatus()
            await appState.refreshTvSources()
            while !Task.isCancelled && scenePhase == .active {
                let waitSec = appState.tvOnline ? 2 : 5
                try? await Task.sleep(for: .seconds(waitSec))
                if appState.activeTv != nil && !draggingSeek && scenePhase == .active {
                    await appState.refreshTvStatus()
                    if let target = pendingSeekMs, let pb = appState.tvStatus?.playback {
                        let movedFromBaseline = pendingSeekBaselineMs.map { abs(pb.posMs - $0) > 1500 } ?? true
                        if movedFromBaseline && abs(pb.posMs - target) <= 4000 {
                            pendingSeekMs = nil
                            pendingSeekBaselineMs = nil
                        }
                    }
                }
            }
        }
    }

    // MARK: - Now Playing & Optimistic Seek Bar

    private func nowPlayingSection(tv: PairedTv) -> some View {
        Section {
            HStack {
                Circle()
                    .fill(appState.tvOnline ? Color.green : Color.red)
                    .frame(width: 9, height: 9)
                VStack(alignment: .leading, spacing: 2) {
                    Text(tv.name).font(.headline)
                    Text("\(tv.host):\(tv.port) · \(appState.tvOnline ? "在线" : "离线")")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                Spacer()
                Button("刷新") {
                    Task { await appState.refreshTvStatus() }
                }
                .buttonStyle(.bordered)
                .controlSize(.small)
            }

            if let pb = appState.tvStatus?.playback {
                VStack(alignment: .leading, spacing: 12) {
                    HStack(spacing: 12) {
                        DoubanPosterView(urlString: pb.poster, width: 52, height: 74)
                        VStack(alignment: .leading, spacing: 4) {
                            Text(pb.titleName)
                                .font(.headline)
                                .lineLimit(1)
                            Text("\(pb.epText) · \(pb.lineName ?? pb.phase)")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                            if let fail = pb.fail, !fail.isEmpty {
                                Text(fail)
                                    .font(.caption2)
                                    .foregroundStyle(.red)
                                    .lineLimit(2)
                            }
                        }
                    }

                    if pb.durMs > 0 {
                        let effectivePos = draggingSeek
                            ? Int64(seekFraction * Double(pb.durMs))
                            : (pendingSeekMs ?? pb.posMs)
                        VStack(spacing: 4) {
                            Slider(
                                value: Binding(
                                    get: {
                                        draggingSeek ? seekFraction : min(max(Double(effectivePos) / Double(pb.durMs), 0), 1)
                                    },
                                    set: { seekFraction = $0 }
                                ),
                                in: 0...1,
                                onEditingChanged: { editing in
                                    draggingSeek = editing
                                    if editing {
                                        pendingSeekTask?.cancel()
                                        pendingSeekMs = nil
                                    } else {
                                        let targetMs = Int64(seekFraction * Double(pb.durMs))
                                        holdOptimisticSeek(targetMs: targetMs, baselineMs: pb.posMs)
                                        Task {
                                            await appState.sendControl(ControlRequest(cmd: "seek_to", posMs: targetMs), silent: true)
                                        }
                                    }
                                }
                            )
                            .tint(CinemaPalette.accent)
                            HStack {
                                Text(formatMs(effectivePos)).font(.caption2.monospacedDigit())
                                Spacer()
                                Text(formatMs(pb.durMs)).font(.caption2.monospacedDigit())
                            }
                            .foregroundStyle(.secondary)
                        }
                    }

                    HStack(spacing: 16) {
                        Button { Task { await appState.sendControl(ControlRequest(cmd: "prev_ep")) } } label: {
                            Image(systemName: "backward.end.fill")
                        }
                        Button {
                            let base = pendingSeekMs ?? pb.posMs
                            let target = max(Int64(0), base - 15_000)
                            if pb.durMs > 0 { holdOptimisticSeek(targetMs: target, baselineMs: pb.posMs) }
                            Task { await appState.sendControl(ControlRequest(cmd: "seek_by", deltaSec: -15), silent: true) }
                        } label: {
                            Image(systemName: "gobackward.15")
                        }
                        Button { Task { await appState.sendControl(ControlRequest(cmd: "toggle_play"), silent: true) } } label: {
                            Image(systemName: pb.playing ? "pause.circle.fill" : "play.circle.fill")
                                .font(.largeTitle)
                                .foregroundStyle(CinemaPalette.accent)
                        }
                        Button {
                            let base = pendingSeekMs ?? pb.posMs
                            let target = pb.durMs > 0 ? min(pb.durMs, base + 15_000) : base + 15_000
                            if pb.durMs > 0 { holdOptimisticSeek(targetMs: target, baselineMs: pb.posMs) }
                            Task { await appState.sendControl(ControlRequest(cmd: "seek_by", deltaSec: 15), silent: true) }
                        } label: {
                            Image(systemName: "goforward.15")
                        }
                        Button { Task { await appState.sendControl(ControlRequest(cmd: "next_ep")) } } label: {
                            Image(systemName: "forward.end.fill")
                        }
                    }
                    .buttonStyle(.borderless)
                    .font(.title3)
                    .frame(maxWidth: .infinity)

                    HStack(spacing: 8) {
                        Button("选集 (\(pb.episodes.count))") { showEpisodesSheet = true }
                            .buttonStyle(.bordered)
                            .controlSize(.small)
                        Button("换线 (\(pb.lines.count))") {
                            Task { await appState.sendControl(ControlRequest(cmd: "discover_lines"), silent: true) }
                            showLinesSheet = true
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                        Button("重试") {
                            Task { await appState.sendControl(ControlRequest(cmd: "retry")) }
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                    }

                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 6) {
                            Text("倍速").font(.caption).foregroundStyle(.secondary)
                            ForEach(speeds, id: \.self) { sp in
                                let active = abs(pb.speed - sp) < 0.05
                                Button(String(format: "%.2gx", sp)) {
                                    Task { await appState.sendControl(ControlRequest(cmd: "set_speed", speed: sp)) }
                                }
                                .font(.caption.weight(active ? .bold : .regular))
                                .buttonStyle(.bordered)
                                .tint(active ? .orange : .secondary)
                                .controlSize(.mini)
                            }
                        }
                    }
                }
                .padding(.vertical, 4)
            } else {
                Text("电视当前页面：\(appState.tvStatus?.route ?? "未知")（暂无正在播放的片子）")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        } header: {
            Text("当前电视")
        }
    }

    // MARK: - Volume, Navigation & Remote Search

    private var remoteControlsSection: some View {
        Section("遥控器") {
            HStack(spacing: 12) {
                Button { Task { await appState.sendControl(ControlRequest(cmd: "vol_down"), silent: true) } } label: {
                    Label("音量-", systemImage: "speaker.wave.1.fill")
                }
                Button { Task { await appState.sendControl(ControlRequest(cmd: "vol_mute"), silent: true) } } label: {
                    Image(systemName: (appState.tvStatus?.volume?.muted == true) ? "speaker.slash.fill" : "speaker.wave.2.fill")
                }
                Button { Task { await appState.sendControl(ControlRequest(cmd: "vol_up"), silent: true) } } label: {
                    Label("音量+", systemImage: "speaker.wave.3.fill")
                }
                Spacer()
                if let vol = appState.tvStatus?.volume {
                    Text("\(vol.level)/\(vol.max)")
                        .font(.caption.monospacedDigit())
                        .foregroundStyle(.secondary)
                }
            }
            .buttonStyle(.bordered)
            .controlSize(.small)

            HStack(spacing: 12) {
                Button { Task { await appState.sendControl(ControlRequest(cmd: "back")) } } label: {
                    Label("返回", systemImage: "chevron.backward")
                        .frame(maxWidth: .infinity)
                }
                Button { Task { await appState.sendControl(ControlRequest(cmd: "home")) } } label: {
                    Label("回到首页", systemImage: "house")
                        .frame(maxWidth: .infinity)
                }
            }
            .buttonStyle(.bordered)

            HStack {
                TextField("在电视上搜索片名…", text: $remoteSearchQuery)
                    .textFieldStyle(.roundedBorder)
                Button("搜电视") {
                    let q = remoteSearchQuery.trimmingCharacters(in: .whitespacesAndNewlines)
                    Task { await appState.sendControl(ControlRequest(cmd: "search", query: q)) }
                }
                .buttonStyle(.borderedProminent)
                .tint(.orange)
            }
        }
    }

    // MARK: - Bidirectional Sync

    private var syncSection: some View {
        Section("双向同步") {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("观看进度与想看清单")
                    if let summary = appState.lastSyncSummary {
                        Text(summary).font(.caption).foregroundStyle(.secondary)
                    }
                }
                Spacer()
                Button(appState.syncing ? "同步中…" : "立即同步") {
                    Task { await appState.syncWithTv() }
                }
                .buttonStyle(.borderedProminent)
                .tint(.orange)
                .disabled(appState.syncing)
            }
        }
    }

    // MARK: - Remote TV Sources

    private var tvSourcesSection: some View {
        Section("电视端片源管理") {
            if let resp = appState.tvSources, !resp.list.isEmpty {
                ForEach(resp.list) { entry in
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(entry.name).font(.subheadline)
                            Text(entry.url).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                        }
                        Spacer()
                        if resp.currentUrl == entry.url {
                            Image(systemName: "checkmark.circle.fill")
                                .foregroundStyle(.orange)
                        } else {
                            Button("使用") {
                                Task { await appState.selectTvSource(url: entry.url) }
                            }
                            .buttonStyle(.bordered)
                            .controlSize(.mini)
                        }
                    }
                    .swipeActions {
                        Button("删除", role: .destructive) {
                            Task { await appState.removeTvSource(url: entry.url) }
                        }
                    }
                }
            } else {
                Text("暂无电视端片源，或在下方直接推送配置地址给电视。")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            VStack(spacing: 8) {
                TextField("片源配置地址 (http/https)", text: $newTvSourceUrl)
                    .textFieldStyle(.roundedBorder)
                    #if os(iOS)
                    .textInputAutocapitalization(.never)
                    .keyboardType(.URL)
                    #endif
                HStack {
                    TextField("备注名（可选）", text: $newTvSourceName)
                        .textFieldStyle(.roundedBorder)
                    Button(addingTvSource ? "推送中…" : "推给电视") {
                        Task { await pushSourceToTv() }
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(.orange)
                    .disabled(addingTvSource || newTvSourceUrl.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
            .padding(.vertical, 4)
        }
    }

    // MARK: - Paired & Discovered TVs

    private var pairedTvsSection: some View {
        Section("已配对电视 (\(appState.pairedTvs.count))") {
            if appState.pairedTvs.isEmpty {
                Text("还没有配对电视。请点击右上角扫码，或在下方选择自动发现的电视 / 手动输入配对。")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            } else {
                ForEach(appState.pairedTvs) { tv in
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(tv.name).font(.subheadline.weight(.medium))
                            Text("\(tv.host):\(tv.port)").font(.caption).foregroundStyle(.secondary)
                        }
                        Spacer()
                        if appState.activeTv?.deviceId == tv.deviceId {
                            Text("当前").font(.caption).foregroundStyle(.orange)
                        } else {
                            Button("切换") { appState.selectTv(tv.deviceId) }
                                .buttonStyle(.bordered)
                                .controlSize(.mini)
                        }
                    }
                    .swipeActions {
                        Button("解绑", role: .destructive) { appState.unpair(tv.deviceId) }
                    }
                }
            }
        }
    }

    private var bonjourSection: some View {
        Section("局域网发现 (Bonjour)") {
            if appState.discoveredTvs.isEmpty {
                HStack(spacing: 8) {
                    ProgressView().controlSize(.small)
                    Text("正在搜索局域网内的 _sstudiotv._tcp 电视…")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            } else {
                ForEach(appState.discoveredTvs) { tv in
                    Button {
                        addressInput = "\(tv.host):\(tv.port)"
                    } label: {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(tv.name).foregroundStyle(.primary)
                                Text("\(tv.host):\(tv.port) \(tv.version.isEmpty ? "" : "· v\(tv.version)")")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                            Spacer()
                            Text("填入").font(.caption).foregroundStyle(.orange)
                        }
                    }
                }
            }
        }
    }

    private var manualPairSection: some View {
        Section("手动配对") {
            TextField("电视 IP:端口 或粘贴 sstudiotv://pair 链接", text: $addressInput)
                #if os(iOS)
                .textInputAutocapitalization(.never)
                #endif
            TextField("6 位配对码（扫码/完整链接可留空）", text: $codeInput)
                #if os(iOS)
                .keyboardType(.numberPad)
                #endif
            if let pairError {
                Text(pairError).font(.caption).foregroundStyle(.red)
            }
            Button(pairing ? "配对中…" : "连接并配对") {
                Task { await submitPair() }
            }
            .disabled(pairing || addressInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
        }
    }

    // MARK: - Sheets

    private func episodesSheet(pb: PlaybackState) -> some View {
        NavigationStack {
            List(pb.episodes) { ep in
                Button {
                    showEpisodesSheet = false
                    Task {
                        await appState.sendControl(ControlRequest(cmd: "select_ep", ep: ep.index, epName: ep.name))
                    }
                } label: {
                    HStack {
                        Text(ep.name).foregroundStyle(.primary)
                        Spacer()
                        if isActiveEpisode(ep, in: pb) {
                            Image(systemName: "checkmark").foregroundStyle(CinemaPalette.accent)
                        }
                    }
                }
            }
            .navigationTitle("选择分集")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭") { showEpisodesSheet = false }
                }
            }
        }
    }

    private func linesSheet(pb: PlaybackState) -> some View {
        NavigationStack {
            List(pb.lines) { line in
                Button {
                    showLinesSheet = false
                    Task {
                        await appState.sendControl(ControlRequest(cmd: "switch_line", lineKey: line.key))
                    }
                } label: {
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("\(line.siteName) · \(line.flag)")
                                .foregroundStyle(line.failed ? .secondary : .primary)
                            Text("\(line.epCount) 集 · \(line.direct ? "直链" : "解析")\(line.failed ? " · 已失败" : "")")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        if line.key == pb.lineKey {
                            Image(systemName: "checkmark").foregroundStyle(.orange)
                        }
                    }
                }
            }
            .navigationTitle("切换线路")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭") { showLinesSheet = false }
                }
            }
        }
    }

    // MARK: - Actions

    private func submitPair() async {
        pairing = true
        pairError = nil
        defer { pairing = false }
        do {
            try await appState.pairWithInput(addressInput, codeOverride: codeInput)
            addressInput = ""
            codeInput = ""
        } catch {
            pairError = error.localizedDescription
        }
    }

    private func handleScannedQr(_ scanned: String) async {
        do {
            try await appState.pairWithInput(scanned)
        } catch {
            addressInput = scanned
            pairError = error.localizedDescription
        }
    }

    private func pushSourceToTv() async {
        addingTvSource = true
        defer { addingTvSource = false }
        await appState.addTvSource(
            url: newTvSourceUrl,
            name: newTvSourceName.isEmpty ? nil : newTvSourceName,
            select: true
        )
        newTvSourceUrl = ""
        newTvSourceName = ""
    }

    private func holdOptimisticSeek(targetMs: Int64, baselineMs: Int64) {
        pendingSeekTask?.cancel()
        pendingSeekMs = targetMs
        pendingSeekBaselineMs = baselineMs
        pendingSeekTask = Task {
            try? await Task.sleep(for: .milliseconds(1600))
            if !Task.isCancelled {
                pendingSeekMs = nil
                pendingSeekBaselineMs = nil
            }
        }
    }

    private func isActiveEpisode(_ ep: EpSummary, in pb: PlaybackState) -> Bool {
        if let epName = pb.epName, !epName.isEmpty {
            if pb.episodes.contains(where: { $0.index == pb.ep && $0.name == epName }) {
                return ep.index == pb.ep && ep.name == epName
            }
            if pb.episodes.contains(where: { $0.name == epName }) {
                return ep.name == epName
            }
        }
        return ep.index == pb.ep
    }

    private func formatMs(_ ms: Int64) -> String {
        let sec = max(Int(ms / 1000), 0)
        let h = sec / 3600
        let m = (sec % 3600) / 60
        let s = sec % 60
        return h > 0 ? String(format: "%d:%02d:%02d", h, m, s) : String(format: "%02d:%02d", m, s)
    }
}
