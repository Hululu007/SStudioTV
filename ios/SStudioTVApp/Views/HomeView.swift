import SStudioCore
import SwiftUI

// MARK: - Home Tab

public struct HomeView: View {
    @EnvironmentObject private var appState: AppState

    public init() {}

    public var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 24) {
                if let tv = appState.activeTv {
                    tvStatusBanner(tv: tv)
                }

                if !appState.continueWatching.isEmpty {
                    continueSection
                }

                if appState.loadingHome && appState.hotTv.isEmpty {
                    ProgressView("正在加载豆瓣片单…")
                        .frame(maxWidth: .infinity, minHeight: 160)
                } else if let err = appState.homeError, appState.hotTv.isEmpty {
                    VStack(spacing: 12) {
                        Text(err).foregroundStyle(.secondary)
                        Button("重试") {
                            Task { await appState.loadHome(force: true) }
                        }
                        .buttonStyle(.borderedProminent)
                    }
                    .frame(maxWidth: .infinity, minHeight: 160)
                } else {
                    posterRow(title: "近期热门剧集", items: appState.hotTv)
                    posterRow(title: "近期热门电影", items: appState.hotMovies)
                }
            }
            .padding(.vertical, 12)
        }
        .background(CinemaPalette.bg.ignoresSafeArea())
        .navigationTitle("SStudioTV")
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button {
                    Task {
                        await appState.syncWithTv()
                        await appState.loadHome(force: true)
                    }
                } label: {
                    Image(systemName: "arrow.clockwise")
                }
            }
        }
        .refreshable {
            await appState.loadHome(force: true)
            await appState.refreshTvStatus()
        }
    }

    private func tvStatusBanner(tv: PairedTv) -> some View {
        HStack(spacing: 12) {
            Circle()
                .fill(appState.tvOnline ? Color.green : Color.secondary)
                .frame(width: 8, height: 8)
            VStack(alignment: .leading, spacing: 2) {
                Text(tv.name)
                    .font(.subheadline.weight(.semibold))
                if let pb = appState.tvStatus?.playback {
                    Text("电视正在播：《\(pb.titleName)》\(pb.epText)")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                } else {
                    Text(appState.tvOnline ? "已连接 · \(tv.host):\(tv.port)" : "电视离线或未启动")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
            Spacer()
            Button(appState.syncing ? "同步中…" : "同步") {
                Task { await appState.syncWithTv() }
            }
            .buttonStyle(.bordered)
            .controlSize(.small)
            .disabled(appState.syncing)
        }
        .padding(12)
        .background(CinemaPalette.surface, in: RoundedRectangle(cornerRadius: 12))
        .overlay(RoundedRectangle(cornerRadius: 12).stroke(Color.white.opacity(0.08), lineWidth: 1))
        .padding(.horizontal)
    }

    private var continueSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("继续观看")
                .font(.title3.bold())
                .padding(.horizontal)

            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(spacing: 12) {
                    ForEach(appState.continueWatching, id: \.0.id) { title, progress in
                        NavigationLink {
                            DetailView(title: title)
                        } label: {
                            VStack(alignment: .leading, spacing: 6) {
                                DoubanPosterView(urlString: title.poster, width: 156, height: 94)
                                    .overlay(alignment: .bottom) {
                                        ProgressView(value: Double(progress.fraction))
                                            .tint(.orange)
                                            .padding(.horizontal, 6)
                                            .padding(.bottom, 6)
                                    }
                                Text(title.name)
                                    .font(.subheadline.weight(.medium))
                                    .foregroundStyle(.primary)
                                    .lineLimit(1)
                                Text("第 \(progress.ep) 集 · 剩 \(progress.remainingMin) 分钟")
                                    .font(.caption2)
                                    .foregroundStyle(.secondary)
                                    .lineLimit(1)
                            }
                            .frame(width: 156)
                        }
                        .buttonStyle(.plain)
                        .contextMenu {
                            if appState.activeTv != nil {
                                Button {
                                    let posMs = progress.finishedEp ? -1 : Int64(progress.positionSec) * 1000
                                    Task {
                                        await appState.castToTv(title: title, ep: progress.ep, epName: progress.epName, posMs: posMs, action: "play")
                                    }
                                } label: {
                                    Label("投到电视播放", systemImage: "tv")
                                }
                            }
                            Button(role: .destructive) {
                                appState.hideFromContinue(title.id)
                            } label: {
                                Label("从继续观看移除", systemImage: "eye.slash")
                            }
                        }
                    }
                }
                .padding(.horizontal)
            }
        }
    }

    private func posterRow(title: String, items: [Title]) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(title)
                .font(.title3.bold())
                .padding(.horizontal)

            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(spacing: 12) {
                    ForEach(items) { item in
                        NavigationLink {
                            DetailView(title: item)
                        } label: {
                            PosterCard(title: item)
                        }
                        .buttonStyle(.plain)
                        .contextMenu {
                            if appState.activeTv != nil {
                                Button {
                                    Task { await appState.castToTv(title: item, ep: 1, epName: nil, posMs: -1, action: "play") }
                                } label: {
                                    Label("投到电视播放", systemImage: "tv")
                                }
                            }
                            Button {
                                appState.toggleWish(item)
                            } label: {
                                Label(
                                    appState.isWished(item.id) ? "移出想看" : "加入想看",
                                    systemImage: appState.isWished(item.id) ? "bookmark.slash" : "bookmark"
                                )
                            }
                        }
                    }
                }
                .padding(.horizontal)
            }
        }
    }
}

// MARK: - Discover / Search Tab

public struct DiscoverView: View {
    @EnvironmentObject private var appState: AppState
    @State private var query = ""
    @State private var mediaType = "tv"
    @State private var sort = "U"
    @State private var selectedTag = ""
    @State private var selectedRegion = ""
    @State private var results: [Title] = []
    @State private var loading = false
    @State private var loadingMore = false
    @State private var hasMore = true
    @State private var errorMsg: String?

    private let sortOptions: [(code: String, label: String)] = [
        ("U", "近期热门"),
        ("S", "高分优先"),
        ("R", "最新上线"),
    ]
    private let tags = ["", "剧情", "悬疑", "喜剧", "科幻", "动画", "纪录片", "犯罪", "爱情"]
    private let regions = ["", "华语", "欧美", "韩国", "日本"]
    private let columns = [GridItem(.adaptive(minimum: 104), spacing: 12)]

    public init() {}

    public var body: some View {
        VStack(spacing: 0) {
            if query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                filterBar
            }

            ScrollView {
                if loading && results.isEmpty {
                    ProgressView("正在找片…")
                        .frame(maxWidth: .infinity, minHeight: 200)
                } else if let errorMsg, results.isEmpty {
                    VStack(spacing: 12) {
                        Text(errorMsg)
                            .foregroundStyle(.secondary)
                        Button("重试") {
                            Task { await loadRecommend(reset: true) }
                        }
                        .buttonStyle(.borderedProminent)
                    }
                    .padding(.top, 48)
                } else {
                    LazyVGrid(columns: columns, spacing: 16) {
                        ForEach(Array(results.enumerated()), id: \.element.id) { idx, item in
                            NavigationLink {
                                DetailView(title: item)
                            } label: {
                                PosterCard(title: item)
                            }
                            .buttonStyle(.plain)
                            .onAppear {
                                if query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                                   hasMore, !loadingMore, idx >= results.count - 6 {
                                    Task { await loadRecommend(reset: false) }
                                }
                            }
                        }
                    }
                    .padding()

                    if loadingMore {
                        ProgressView()
                            .padding(.vertical, 16)
                    }
                }
            }
        }
        .background(CinemaPalette.bg.ignoresSafeArea())
        .navigationTitle("找片")
        .searchable(text: $query, prompt: "搜中文片名、英文原名")
        .onSubmit(of: .search) {
            Task { await performSearch() }
        }
        .onChange(of: query) { newValue in
            if newValue.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                Task { await loadRecommend(reset: true) }
            }
        }
        .refreshable {
            if query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                await loadRecommend(reset: true)
            } else {
                await performSearch()
            }
        }
        .task {
            if results.isEmpty { await loadRecommend(reset: true) }
        }
    }

    private var filterBar: some View {
        VStack(spacing: 8) {
            Picker("分类", selection: $mediaType) {
                Text("剧集").tag("tv")
                Text("电影").tag("movie")
            }
            .pickerStyle(.segmented)
            .padding(.horizontal)
            .onChange(of: mediaType) { _ in Task { await loadRecommend(reset: true) } }

            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(sortOptions, id: \.code) { opt in
                        let active = sort == opt.code
                        Button(opt.label) {
                            sort = opt.code
                            Task { await loadRecommend(reset: true) }
                        }
                        .font(.caption.weight(active ? .semibold : .regular))
                        .padding(.horizontal, 11)
                        .padding(.vertical, 5)
                        .background(active ? CinemaPalette.accent : CinemaPalette.surface, in: Capsule())
                        .foregroundStyle(active ? .black : .primary)
                    }
                    Divider().frame(height: 14)
                    ForEach(regions, id: \.self) { reg in
                        let active = selectedRegion == reg
                        Button(reg.isEmpty ? "全地区" : reg) {
                            selectedRegion = reg
                            Task { await loadRecommend(reset: true) }
                        }
                        .font(.caption.weight(active ? .semibold : .regular))
                        .padding(.horizontal, 11)
                        .padding(.vertical, 5)
                        .background(active ? CinemaPalette.accent.opacity(0.24) : CinemaPalette.surface, in: Capsule())
                        .overlay(Capsule().stroke(active ? CinemaPalette.accent : Color.clear, lineWidth: 1))
                        .foregroundStyle(active ? CinemaPalette.accent : .primary)
                    }
                }
                .padding(.horizontal)
            }

            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(tags, id: \.self) { tag in
                        let active = selectedTag == tag
                        Button(tag.isEmpty ? "全部类型" : tag) {
                            selectedTag = tag
                            Task { await loadRecommend(reset: true) }
                        }
                        .font(.caption.weight(active ? .semibold : .regular))
                        .padding(.horizontal, 12)
                        .padding(.vertical, 6)
                        .background(active ? CinemaPalette.accent : CinemaPalette.surface, in: Capsule())
                        .foregroundStyle(active ? .black : .primary)
                    }
                }
                .padding(.horizontal)
            }
        }
        .padding(.vertical, 8)
    }

    private func loadRecommend(reset: Bool) async {
        if reset {
            loading = true
            errorMsg = nil
            hasMore = true
        } else {
            guard !loading && !loadingMore && hasMore else { return }
            loadingMore = true
        }
        defer {
            loading = false
            loadingMore = false
        }
        do {
            let tagList = [selectedTag, selectedRegion].filter { !$0.isEmpty }
            let start = reset ? 0 : results.count
            let page = try await appState.douban.recommend(type: mediaType, tags: tagList, sort: sort, start: start, count: 24)
            if reset {
                results = page
            } else {
                let seen = Set(results.map(\.id))
                let fresh = page.filter { !seen.contains($0.id) }
                results.append(contentsOf: fresh)
                if fresh.isEmpty { hasMore = false }
            }
            if page.count < 24 { hasMore = false }
        } catch {
            if reset { errorMsg = error.localizedDescription }
        }
    }

    private func performSearch() async {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return }
        loading = true
        errorMsg = nil
        hasMore = false
        defer { loading = false }
        do {
            results = try await appState.douban.search(query: q)
            if results.isEmpty { errorMsg = "豆瓣没找到「\(q)」" }
        } catch {
            errorMsg = error.localizedDescription
        }
    }
}

// MARK: - Wish List Tab

public struct WishView: View {
    @EnvironmentObject private var appState: AppState
    private let columns = [GridItem(.adaptive(minimum: 104), spacing: 12)]

    public init() {}

    public var body: some View {
        Group {
            if appState.wishTitles.isEmpty {
                VStack(spacing: 12) {
                    Image(systemName: "bookmark")
                        .font(.largeTitle)
                        .foregroundStyle(.secondary)
                    Text("还没有加入想看的片子")
                        .foregroundStyle(.secondary)
                    if appState.activeTv != nil {
                        Button("从电视同步想看清单") {
                            Task { await appState.syncWithTv() }
                        }
                        .buttonStyle(.borderedProminent)
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                ScrollView {
                    LazyVGrid(columns: columns, spacing: 16) {
                        ForEach(appState.wishTitles) { title in
                            NavigationLink {
                                DetailView(title: title)
                            } label: {
                                PosterCard(title: title)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding()
                }
            }
        }
        .background(CinemaPalette.bg.ignoresSafeArea())
        .navigationTitle("想看 (\(appState.wishTitles.count))")
        .toolbar {
            if appState.activeTv != nil {
                ToolbarItem(placement: .primaryAction) {
                    Button(appState.syncing ? "同步中" : "同步") {
                        Task { await appState.syncWithTv() }
                    }
                    .disabled(appState.syncing)
                }
            }
        }
    }
}

// MARK: - Shared Poster Card & Referer-Aware Douban Image Loader

public struct PosterCard: View {
    public let title: Title

    public init(title: Title) {
        self.title = title
    }

    public var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            DoubanPosterView(urlString: title.poster, width: 108, height: 156)
                .overlay(alignment: .topTrailing) {
                    if let score = title.scoreText {
                        Text(score)
                            .font(.caption2.bold())
                            .foregroundStyle(.white)
                            .padding(.horizontal, 6)
                            .padding(.vertical, 2)
                            .background(Color.black.opacity(0.76), in: Capsule())
                            .padding(6)
                    }
                }
            Text(title.name)
                .font(.caption.weight(.medium))
                .foregroundStyle(.primary)
                .lineLimit(1)
            Text(title.year > 0 ? "\(title.year) · \(title.kind.label)" : title.kind.label)
                .font(.caption2)
                .foregroundStyle(.secondary)
                .lineLimit(1)
        }
        .frame(width: 108)
    }
}

public struct DoubanPosterView: View {
    public let urlString: String?
    public let width: CGFloat
    public let height: CGFloat

    #if os(iOS)
    @State private var uiImage: UIImage?
    #else
    @State private var imageData: Data?
    #endif

    public init(urlString: String?, width: CGFloat, height: CGFloat) {
        self.urlString = urlString
        self.width = width
        self.height = height
        #if os(iOS)
        if let urlString, let cached = PosterImageCache.shared.image(for: urlString) {
            _uiImage = State(initialValue: cached)
        }
        #else
        if let urlString, let cached = PosterImageCache.shared.data(for: urlString) {
            _imageData = State(initialValue: cached)
        }
        #endif
    }

    public var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: 10)
                .fill(CinemaPalette.surface)
            #if os(iOS)
            if let uiImage {
                Image(uiImage: uiImage)
                    .resizable()
                    .scaledToFill()
            } else {
                Image(systemName: "film")
                    .foregroundStyle(.secondary)
            }
            #else
            if let data = imageData, let ns = NSImage(data: data) {
                Image(nsImage: ns)
                    .resizable()
                    .scaledToFill()
            } else {
                Image(systemName: "film")
                    .foregroundStyle(.secondary)
            }
            #endif
        }
        .frame(width: width, height: height)
        .clipShape(RoundedRectangle(cornerRadius: 10))
        .task(id: urlString) {
            await loadImage()
        }
    }

    private func loadImage() async {
        guard let urlString, let url = URL(string: urlString) else { return }
        #if os(iOS)
        if let cached = PosterImageCache.shared.image(for: urlString) {
            uiImage = cached
            return
        }
        #else
        if let cached = PosterImageCache.shared.data(for: urlString) {
            imageData = cached
            return
        }
        #endif
        var req = URLRequest(url: url, cachePolicy: .returnCacheDataElseLoad, timeoutInterval: 12)
        if urlString.contains("doubanio.com") {
            req.setValue(DoubanClient.referer, forHTTPHeaderField: "Referer")
            req.setValue(DoubanClient.userAgent, forHTTPHeaderField: "User-Agent")
        }
        if let (data, _) = try? await URLSession.shared.data(for: req) {
            #if os(iOS)
            if let decoded = UIImage(data: data) {
                PosterImageCache.shared.store(decoded, for: urlString)
                uiImage = decoded
            }
            #else
            PosterImageCache.shared.store(data, for: urlString)
            imageData = data
            #endif
        }
    }
}
