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
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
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
    @State private var results: [Title] = []
    @State private var loading = false
    @State private var errorMsg: String?

    private let tags = ["", "剧情", "悬疑", "喜剧", "科幻", "动画", "纪录片", "犯罪", "爱情"]
    private let columns = [GridItem(.adaptive(minimum: 104), spacing: 12)]

    public init() {}

    public var body: some View {
        VStack(spacing: 0) {
            if query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                filterBar
            }

            ScrollView {
                if loading {
                    ProgressView("正在找片…")
                        .frame(maxWidth: .infinity, minHeight: 200)
                } else if let errorMsg {
                    Text(errorMsg)
                        .foregroundStyle(.secondary)
                        .padding(.top, 48)
                } else {
                    LazyVGrid(columns: columns, spacing: 16) {
                        ForEach(results) { item in
                            NavigationLink {
                                DetailView(title: item)
                            } label: {
                                PosterCard(title: item)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding()
                }
            }
        }
        .navigationTitle("找片")
        .searchable(text: $query, prompt: "搜中文片名、英文原名")
        .onSubmit(of: .search) {
            Task { await performSearch() }
        }
        .onChange(of: query) { newValue in
            if newValue.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                Task { await loadRecommend() }
            }
        }
        .task {
            if results.isEmpty { await loadRecommend() }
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
            .onChange(of: mediaType) { _ in Task { await loadRecommend() } }

            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(tags, id: \.self) { tag in
                        let active = selectedTag == tag
                        Button(tag.isEmpty ? "全部" : tag) {
                            selectedTag = tag
                            Task { await loadRecommend() }
                        }
                        .font(.caption.weight(active ? .semibold : .regular))
                        .padding(.horizontal, 12)
                        .padding(.vertical, 6)
                        .background(active ? Color.orange : Color.secondary.opacity(0.15), in: Capsule())
                        .foregroundStyle(active ? .white : .primary)
                    }
                }
                .padding(.horizontal)
            }
        }
        .padding(.vertical, 8)
    }

    private func loadRecommend() async {
        loading = true
        errorMsg = nil
        defer { loading = false }
        do {
            let tagList = selectedTag.isEmpty ? [] : [selectedTag]
            results = try await appState.douban.recommend(type: mediaType, tags: tagList, sort: sort, start: 0, count: 24)
        } catch {
            errorMsg = error.localizedDescription
        }
    }

    private func performSearch() async {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return }
        loading = true
        errorMsg = nil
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
                            .background(Color.black.opacity(0.72), in: Capsule())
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

    @State private var imageData: Data?

    public init(urlString: String?, width: CGFloat, height: CGFloat) {
        self.urlString = urlString
        self.width = width
        self.height = height
    }

    public var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: 10)
                .fill(Color.secondary.opacity(0.18))
            if let data = imageData, let img = decodedImage(from: data) {
                img
                    .resizable()
                    .scaledToFill()
            } else {
                Image(systemName: "film")
                    .foregroundStyle(.secondary)
            }
        }
        .frame(width: width, height: height)
        .clipShape(RoundedRectangle(cornerRadius: 10))
        .task(id: urlString) {
            await loadImage()
        }
    }

    private func loadImage() async {
        guard let urlString, let url = URL(string: urlString) else { return }
        var req = URLRequest(url: url, cachePolicy: .returnCacheDataElseLoad, timeoutInterval: 12)
        if urlString.contains("doubanio.com") {
            req.setValue(DoubanClient.referer, forHTTPHeaderField: "Referer")
            req.setValue(DoubanClient.userAgent, forHTTPHeaderField: "User-Agent")
        }
        if let (data, _) = try? await URLSession.shared.data(for: req) {
            imageData = data
        }
    }

    private func decodedImage(from data: Data) -> Image? {
        #if os(iOS)
        return UIImage(data: data).map(Image.init(uiImage:))
        #else
        return NSImage(data: data).map(Image.init(nsImage:))
        #endif
    }
}
