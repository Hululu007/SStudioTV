import Foundation
import SStudioCore
import SwiftUI

public struct LocalPlaybackItem: Identifiable, Sendable, Equatable {
    public var id: String { "\(titleId)|\(url)" }
    public var title: Title?
    public var titleId: String
    public var displayTitle: String
    public var ep: Int
    public var epName: String?
    public var url: String
    public var headers: [String: String]
    public var episodes: [Episode]
    public var startPositionSec: Int
    public var site: SiteCfg?
    public var flagName: String?

    public init(
        title: Title? = nil,
        titleId: String,
        displayTitle: String,
        ep: Int = 1,
        epName: String? = nil,
        url: String,
        headers: [String: String] = [:],
        episodes: [Episode] = [],
        startPositionSec: Int = 0,
        site: SiteCfg? = nil,
        flagName: String? = nil
    ) {
        self.title = title
        self.titleId = titleId
        self.displayTitle = displayTitle
        self.ep = ep
        self.epName = epName
        self.url = url
        self.headers = headers
        self.episodes = episodes
        self.startPositionSec = startPositionSec
        self.site = site
        self.flagName = flagName
    }
}

@MainActor
public final class AppState: ObservableObject {
    public let linkClient = TvLinkClient()
    public let discovery = TvDiscoveryManager()
    public let douban = DoubanClient()
    public let cms = CmsClient()

    // MARK: - Paired TVs & Remote State
    @Published public var pairedTvs: [PairedTv] = []
    @Published public var activeTvId: String?
    @Published public var discoveredTvs: [DiscoveredTv] = []
    @Published public var tvOnline: Bool = false
    @Published public var tvStatus: TvStatus?
    @Published public var tvSources: SourcesResponse?
    @Published public var syncing: Bool = false
    @Published public var lastSyncSummary: String?

    // MARK: - Catalog & Synced Store
    @Published public var store = StoreSnapshot()
    @Published public var hotTv: [Title] = []
    @Published public var hotMovies: [Title] = []
    @Published public var loadingHome: Bool = false
    @Published public var homeError: String?

    // MARK: - Local B-Tier Sources & Live
    @Published public var localSources: [SourceEntry] = []
    @Published public var currentLocalSourceUrl: String?
    @Published public var currentConfig: TvConfig?
    @Published public var liveGroups: [ChannelGroup] = []
    @Published public var selectedLiveSourceIndex: Int = 0
    @Published public var loadingLive: Bool = false
    @Published public var liveError: String?

    // MARK: - Playback & Feedback
    @Published public var activePlayback: LocalPlaybackItem?
    @Published public var toastMessage: String?

    private let defaults = UserDefaults.standard
    private let encoder = JSONEncoder()
    private let decoder = JSONDecoder()

    private enum Keys {
        static let pairedTvs = "sstudio.pairedTvs"
        static let activeTvId = "sstudio.activeTvId"
        static let storeSnapshot = "sstudio.storeSnapshot"
        static let localSources = "sstudio.localSources"
        static let currentSourceUrl = "sstudio.currentSourceUrl"
    }

    public init() {
        loadPersistedState()
    }

    public var activeTv: PairedTv? {
        pairedTvs.first { $0.deviceId == activeTvId } ?? pairedTvs.first
    }

    public var continueWatching: [(Title, SStudioCore.Progress)] {
        store.progress.values
            .filter { !$0.hiddenFromContinue }
            .sorted { $0.lastWatched > $1.lastWatched }
            .compactMap { p in store.titles[p.titleId].map { ($0, p) } }
    }

    public var wishTitles: [Title] {
        store.wish.compactMap { store.titles[$0] }
    }

    public func isWished(_ titleId: String) -> Bool {
        store.wish.contains(titleId)
    }

    public func showToast(_ message: String) {
        toastMessage = message
        Task { [weak self] in
            try? await Task.sleep(for: .seconds(2.5))
            if self?.toastMessage == message {
                self?.toastMessage = nil
            }
        }
    }

    // MARK: - Bonjour Discovery

    public func startDiscovery() {
        let snapshot = pairedTvs
        Task { [weak self] in
            guard let self else { return }
            await self.discovery.start(pairedTvs: snapshot) { [weak self] event in
                Task { @MainActor [weak self] in
                    guard let self else { return }
                    self.discoveredTvs = event.discovered
                    if !event.verifiedUpdates.isEmpty {
                        var changed = false
                        for upd in event.verifiedUpdates {
                            if let idx = self.pairedTvs.firstIndex(where: { $0.deviceId == upd.deviceId }) {
                                self.pairedTvs[idx] = upd
                                changed = true
                            }
                        }
                        if changed { self.persistPaired() }
                    }
                }
            }
        }
    }

    public func stopDiscovery() {
        Task { await discovery.stop() }
    }

    // MARK: - Pairing & Remote Control

    public func pair(host: String, port: Int, code: String) async throws {
        let tv = try await linkClient.pair(host: host, port: port, code: code, clientName: deviceClientName())
        registerPairedTv(tv)
    }

    public func pairWithInput(_ raw: String, codeOverride: String? = nil) async throws {
        let tv = try await linkClient.pairWithInput(raw, codeOverride: codeOverride, clientName: deviceClientName())
        registerPairedTv(tv)
    }

    private func registerPairedTv(_ tv: PairedTv) {
        if let idx = pairedTvs.firstIndex(where: { $0.deviceId == tv.deviceId }) {
            pairedTvs[idx] = tv
        } else {
            pairedTvs.insert(tv, at: 0)
        }
        activeTvId = tv.deviceId
        tvOnline = true
        persistPaired()
        let snapshot = pairedTvs
        Task { await discovery.updatePairedTvs(snapshot) }
        showToast("已配对 \(tv.name)")
        Task {
            await refreshTvStatus()
            await syncWithTv()
        }
    }

    public func selectTv(_ deviceId: String) {
        guard pairedTvs.contains(where: { $0.deviceId == deviceId }) else { return }
        activeTvId = deviceId
        tvOnline = false
        tvStatus = nil
        persistPaired()
        Task { await refreshTvStatus() }
    }

    public func unpair(_ deviceId: String) {
        pairedTvs.removeAll { $0.deviceId == deviceId }
        if activeTvId == deviceId {
            activeTvId = pairedTvs.first?.deviceId
            tvOnline = false
            tvStatus = nil
        }
        persistPaired()
    }

    public func refreshTvStatus() async {
        guard let tv = activeTv else {
            tvOnline = false
            tvStatus = nil
            return
        }
        do {
            let status = try await linkClient.refreshStatus(tv: tv)
            tvStatus = status
            tvOnline = true
        } catch {
            tvOnline = false
        }
    }

    public func castToTv(title: Title, ep: Int = 1, epName: String? = nil, posMs: Int64 = -1, action: String = "play") async {
        guard let tv = activeTv else {
            showToast("请先在「电视」页配对一台电视")
            return
        }
        upsertTitle(title)
        do {
            let msg = try await linkClient.cast(tv: tv, title: title, ep: ep, epName: epName, posMs: posMs, action: action)
            tvOnline = true
            showToast(msg)
            await refreshTvStatus()
        } catch {
            showToast(error.localizedDescription)
        }
    }

    public func sendControl(_ req: ControlRequest, silent: Bool = false) async {
        guard let tv = activeTv else {
            if !silent { showToast("请先配对电视") }
            return
        }
        do {
            let msg = try await linkClient.control(tv: tv, request: req)
            tvOnline = true
            if !silent && !msg.isEmpty { showToast(msg) }
            await refreshTvStatus()
        } catch {
            if !silent { showToast(error.localizedDescription) }
        }
    }

    public func syncWithTv() async {
        guard let tv = activeTv, !syncing else { return }
        syncing = true
        defer { syncing = false }
        do {
            let outgoing = LinkSync.exportPayload(from: store)
            let remoteMerged = try await linkClient.sync(tv: tv, payload: outgoing)
            let result = LinkSync.merge(local: store, remote: remoteMerged)
            store.progress = result.progress
            store.wish = result.wish
            store.wishOps = result.wishOps
            store.hidden = result.hidden
            store.hiddenOps = result.hiddenOps
            for t in result.titlesToUpsert {
                store.titles[t.id] = t
            }
            persistStore()
            tvOnline = true
            if result.progressUpdated == 0 && result.wishAddedOrChanged == 0 {
                lastSyncSummary = "已是最新"
            } else {
                lastSyncSummary = "进度 \(result.progressUpdated) · 想看 \(result.wishAddedOrChanged)"
            }
        } catch {
            tvOnline = false
            lastSyncSummary = "同步失败：\(error.localizedDescription)"
        }
    }

    public func refreshTvSources() async {
        guard let tv = activeTv else { return }
        do {
            tvSources = try await linkClient.listSources(tv: tv)
            tvOnline = true
        } catch {
            showToast("读取电视片源失败：\(error.localizedDescription)")
        }
    }

    public func addTvSource(url: String, name: String?, select: Bool) async {
        guard let tv = activeTv else { return }
        do {
            let resp = try await linkClient.addSource(tv: tv, url: url, name: name, select: select)
            tvSources = resp
            showToast("电视已添加 \(resp.added?.count ?? 1) 个片源")
        } catch {
            showToast(error.localizedDescription)
        }
    }

    public func selectTvSource(url: String) async {
        guard let tv = activeTv else { return }
        do {
            tvSources = try await linkClient.selectSource(tv: tv, url: url)
            showToast("已切换电视片源")
        } catch {
            showToast(error.localizedDescription)
        }
    }

    public func removeTvSource(url: String) async {
        guard let tv = activeTv else { return }
        do {
            tvSources = try await linkClient.removeSource(tv: tv, url: url)
            showToast("已删除电视片源")
        } catch {
            showToast(error.localizedDescription)
        }
    }

    // MARK: - Local Store Mutations

    public func upsertTitle(_ title: Title) {
        guard title.isValid else { return }
        if let old = store.titles[title.id], old.full && !title.full {
            var kept = old
            kept.score = title.score ?? old.score
            kept.ratingCount = max(title.ratingCount, old.ratingCount)
            kept.poster = old.poster ?? title.poster
            store.titles[title.id] = kept.withEpsFrom(title)
        } else {
            store.titles[title.id] = title
        }
        persistStore()
    }

    public func toggleWish(_ title: Title) {
        upsertTitle(title)
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        if let idx = store.wish.firstIndex(of: title.id) {
            store.wish.remove(at: idx)
            store.wishOps[title.id] = SyncOp(present: false, at: now)
            showToast("已移出想看")
        } else {
            store.wish.insert(title.id, at: 0)
            store.wishOps[title.id] = SyncOp(present: true, at: now)
            store.hidden.removeAll { $0 == title.id }
            store.hiddenOps[title.id] = SyncOp(present: false, at: now)
            showToast("已加入想看")
        }
        persistStore()
    }

    public func recordLocalProgress(title: Title?, titleId: String, ep: Int, epName: String?, positionSec: Int, durationSec: Int) {
        if let title { upsertTitle(title) }
        guard !titleId.isEmpty, durationSec > 0 else { return }
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        store.progress[titleId] = SStudioCore.Progress(
            titleId: titleId,
            ep: max(ep, 1),
            positionSec: max(positionSec, 0),
            durationSec: durationSec,
            lastWatched: now,
            epName: epName,
            hiddenFromContinue: false
        )
        persistStore()
    }

    public func hideFromContinue(_ titleId: String) {
        guard var p = store.progress[titleId] else { return }
        p.hiddenFromContinue = true
        p.lastWatched = max(p.lastWatched + 1, Int64(Date().timeIntervalSince1970 * 1000))
        store.progress[titleId] = p
        persistStore()
        showToast("已从继续观看移除")
    }

    // MARK: - Douban Catalog

    public func loadHome(force: Bool = false) async {
        if !force && (!hotTv.isEmpty || !hotMovies.isEmpty) { return }
        loadingHome = true
        homeError = nil
        defer { loadingHome = false }
        do {
            async let tvList = douban.recentHot(type: "tv", limit: 20)
            async let movieList = douban.recentHot(type: "movie", limit: 20)
            let (tvs, movies) = try await (tvList, movieList)
            hotTv = tvs
            hotMovies = movies
            for t in tvs + movies { upsertTitle(t) }
        } catch {
            homeError = error.localizedDescription
        }
    }

    public func loadDetail(for title: Title) async -> Title {
        do {
            let full = try await douban.detail(id: title.id, dtype: title.dtype)
            upsertTitle(full)
            return full
        } catch {
            return store.titles[title.id] ?? title
        }
    }

    // MARK: - Local B-Tier TVBox Sources & Live

    public func addLocalSource(name: String?, rawUrl: String) async throws {
        var u = rawUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        if !u.hasPrefix("http://") && !u.hasPrefix("https://") {
            u = "http://\(u)"
        }
        guard let url = URL(string: u) else {
            throw ConfigDecoderError.invalidJson("片源地址格式无效")
        }
        var req = URLRequest(url: url, timeoutInterval: 30)
        req.setValue("okhttp/4.12.0", forHTTPHeaderField: "User-Agent")
        let (data, _) = try await URLSession.shared.data(for: req)
        let rawText = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .isoLatin1) ?? ""
        let decoded = try ConfigDecoder.decode(rawText)
        let depots = ConfigDecoder.depots(decoded)
        let addedEntries: [SourceEntry]
        if !depots.isEmpty {
            addedEntries = depots.map { SourceEntry(name: $0.name, url: ConfigDecoder.resolve(base: u, path: $0.url)) }
        } else {
            let cfg = try ConfigDecoder.parse(url: u, text: decoded)
            guard !cfg.sites.isEmpty || !cfg.lives.isEmpty else {
                throw ConfigDecoderError.emptyConfig
            }
            let defaultName = url.host?.replacingOccurrences(of: "www.", with: "") ?? String(u.prefix(24))
            let trimmed = name?.trimmingCharacters(in: .whitespacesAndNewlines)
            addedEntries = [SourceEntry(name: trimmed?.isEmpty == false ? trimmed! : defaultName, url: u)]
            currentConfig = cfg
        }
        for e in addedEntries where !localSources.contains(where: { $0.url == e.url }) {
            localSources.append(e)
        }
        if currentLocalSourceUrl == nil, let first = addedEntries.first {
            currentLocalSourceUrl = first.url
        }
        persistSources()
        showToast("已添加 \(addedEntries.count) 个本地片源")
        await loadCurrentConfig()
    }

    public func selectLocalSource(_ entry: SourceEntry) {
        currentLocalSourceUrl = entry.url
        currentConfig = nil
        liveGroups = []
        selectedLiveSourceIndex = 0
        persistSources()
        Task { await loadCurrentConfig() }
    }

    public func removeLocalSource(_ entry: SourceEntry) {
        localSources.removeAll { $0.url == entry.url }
        if currentLocalSourceUrl == entry.url {
            currentLocalSourceUrl = localSources.first?.url
            currentConfig = nil
            liveGroups = []
        }
        persistSources()
    }

    public func loadCurrentConfig() async {
        guard let url = currentLocalSourceUrl else { return }
        if currentConfig?.url == url { return }
        if let loaded = try? await ConfigDecoder.load(url: url) {
            currentConfig = loaded
        }
    }

    public func loadLiveChannels(force: Bool = false) async {
        await loadCurrentConfig()
        guard let cfg = currentConfig, !cfg.lives.isEmpty else {
            liveGroups = []
            liveError = currentLocalSourceUrl == nil ? "请先在「电视 → 本地片源」添加 TVBox 配置地址" : "当前片源里没有直播配置"
            return
        }
        let idx = min(max(selectedLiveSourceIndex, 0), cfg.lives.count - 1)
        let source = cfg.lives[idx]
        if !force && !liveGroups.isEmpty { return }
        loadingLive = true
        liveError = nil
        defer { loadingLive = false }
        do {
            liveGroups = try await LiveParser.load(source: source)
            if liveGroups.isEmpty {
                liveError = "「\(source.name)」里没有频道"
            }
        } catch {
            liveGroups = []
            liveError = "直播源下载失败：\(error.localizedDescription)"
        }
    }

    public func searchLocalCmsStreams(for titleName: String) async -> [SiteSearchHit] {
        await loadCurrentConfig()
        guard let cfg = currentConfig else { return [] }
        return await cms.searchAcross(config: cfg, query: titleName)
    }

    // MARK: - Persistence

    private func loadPersistedState() {
        if let data = defaults.data(forKey: Keys.pairedTvs),
           let decoded = try? decoder.decode([PairedTv].self, from: data) {
            pairedTvs = decoded.filter { LinkAuth.isSafeHost($0.host) && (1...65535).contains($0.port) }
        }
        activeTvId = defaults.string(forKey: Keys.activeTvId) ?? pairedTvs.first?.deviceId
        if let data = defaults.data(forKey: Keys.storeSnapshot),
           let decoded = try? decoder.decode(StoreSnapshot.self, from: data) {
            store = decoded
        }
        if let data = defaults.data(forKey: Keys.localSources),
           let decoded = try? decoder.decode([SourceEntry].self, from: data) {
            localSources = decoded
        }
        currentLocalSourceUrl = defaults.string(forKey: Keys.currentSourceUrl) ?? localSources.first?.url
    }

    private func persistPaired() {
        if let data = try? encoder.encode(pairedTvs) {
            defaults.set(data, forKey: Keys.pairedTvs)
        }
        defaults.set(activeTvId, forKey: Keys.activeTvId)
    }

    private func persistStore() {
        if let data = try? encoder.encode(store) {
            defaults.set(data, forKey: Keys.storeSnapshot)
        }
    }

    private func persistSources() {
        if let data = try? encoder.encode(localSources) {
            defaults.set(data, forKey: Keys.localSources)
        }
        defaults.set(currentLocalSourceUrl, forKey: Keys.currentSourceUrl)
    }

    private func deviceClientName() -> String {
        #if os(iOS)
        return UIDevice.current.name
        #else
        return Host.current().localizedName ?? "Mac"
        #endif
    }
}
