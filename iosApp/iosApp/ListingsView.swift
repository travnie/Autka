import AutkaShared
import Foundation
import SwiftUI

struct ListingsView: View {
    private static let pageSize = 50

    @EnvironmentObject private var access: BackendAccess

    @State private var query = ""
    @State private var region = SearchRegion.all
    @State private var filters = ListingsFilters()
    @State private var offers: [CarOffer] = []
    @State private var availableSources: [SourceHealth] = []
    @State private var isLoading = false
    @State private var loadFailed = false
    @State private var reachedEnd = false
    @State private var nextOffset = 0
    @State private var requestGeneration = 0
    @State private var loadedSessionID: UUID?
    @State private var showMarketplaces = false
    @State private var contentSessionID: UUID?
    @State private var showMap = false
    @State private var showFilters = false

    private var hasCurrentContent: Bool {
        access.signedIn && contentSessionID == access.sessionID
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    Picker("Region", selection: $region) {
                        ForEach(SearchRegion.allCases) { choice in
                            Text(choice.title).tag(choice)
                        }
                    }
                    .pickerStyle(.segmented)
                }

                BackendSignInSection()

                if access.signedIn && access.failure == .signOut {
                    Section {
                        Text("Could not sign out. Retry from the menu.")
                            .foregroundStyle(.red)
                    }
                }

                if loadFailed && access.signedIn {
                    Section {
                        Text("Cars could not be refreshed.")
                            .foregroundStyle(.red)
                        Button("Retry") {
                            Task { await refresh() }
                        }
                        .disabled(isLoading)
                    }
                }

                if hasCurrentContent && isLoading && offers.isEmpty {
                    Section {
                        HStack {
                            Spacer()
                            ProgressView("Loading cars…")
                            Spacer()
                        }
                    }
                } else if !hasCurrentContent || (offers.isEmpty && !loadFailed) {
                    Section {
                        if access.signedIn {
                            Text("No cars match this search yet.")
                                .foregroundStyle(.secondary)
                        }
                        Button("Search marketplaces") {
                            showMarketplaces = true
                        }
                    }
                } else {
                    Section {
                        ForEach(offers, id: \.id) { offer in
                            NavigationLink {
                                if hasCurrentContent { OfferDetailView(offer: offer) }
                            } label: {
                                OfferRow(offer: offer)
                            }
                        }

                        if access.signedIn && !reachedEnd {
                            Button {
                                Task { await loadNextPage() }
                            } label: {
                                HStack {
                                    Spacer()
                                    if isLoading {
                                        ProgressView()
                                    } else {
                                        Text("Load more")
                                    }
                                    Spacer()
                                }
                            }
                            .disabled(isLoading)
                        }
                    }
                }
            }
            .navigationTitle("Autka")
            .searchable(text: $query, prompt: "Search cars")
            .onSubmit(of: .search) {
                Task { await refresh() }
            }
            .onChange(of: query) { _ in
                requestGeneration += 1
                isLoading = false
                loadFailed = false
            }
            .onChange(of: region) { _ in
                Task { await refresh() }
            }
            .refreshable {
                await refresh()
                if loadedSessionID != access.sessionID { await loadSources() }
            }
            .toolbar {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    Button {
                        showMap = true
                    } label: {
                        Label(String(localized: "Map", table: "Map"), systemImage: "map")
                            .labelStyle(.iconOnly)
                    }
                    .disabled(!hasCurrentContent || offers.isEmpty)

                    Button {
                        showFilters = true
                    } label: {
                        Label(
                            String(localized: "Filters", table: "Filters"),
                            systemImage: filters.activeCount > 0
                                ? "line.3.horizontal.decrease.circle.fill"
                                : "line.3.horizontal.decrease.circle"
                        )
                        .labelStyle(.iconOnly)
                    }

                    Button {
                        showMarketplaces = true
                    } label: {
                        Image(systemName: "arrow.up.right.square")
                    }
                    .accessibilityLabel("Search marketplaces")

                    if access.signedIn {
                        Menu {
                            Button("Sign out of backend") { access.signOut() }
                        } label: {
                            Label("Backend session", systemImage: "person.crop.circle")
                                .labelStyle(.iconOnly)
                        }
                    }
                }
            }
            .sheet(isPresented: $showMap) {
                if hasCurrentContent { OffersMapView(offers: offers) }
            }
            .sheet(isPresented: $showFilters) {
                ListingsFiltersView(
                    filters: filters,
                    availableSources: hasCurrentContent ? availableSources : []
                ) { updated in
                    filters = updated
                    Task { await refresh() }
                }
            }
            .task(id: access.sessionID) {
                guard let sessionID = access.sessionID, loadedSessionID != sessionID else { return }
                await refresh()
                guard !Task.isCancelled else { return }
                await loadSources()
            }
        }
        .id(access.sessionID)
        .sheet(isPresented: $showMarketplaces) {
            MarketplaceSearchView()
        }
        .onChange(of: access.sessionID) { sessionID in
            if sessionID != contentSessionID { clearBackendContent() }
        }
    }

    private func clearBackendContent() {
        requestGeneration += 1
        loadedSessionID = nil
        offers = []
        availableSources = []
        isLoading = false
        loadFailed = false
        reachedEnd = false
        nextOffset = 0
        showMap = false
        showFilters = false
        contentSessionID = nil
    }

    @MainActor
    private func loadSources() async {
        guard let sessionID = access.sessionID,
              let decoded = await SourceCatalog.fetch(using: access),
              access.sessionID == sessionID, !Task.isCancelled else { return }
        availableSources = decoded.sorted { lhs, rhs in
            if lhs.enabled != rhs.enabled {
                return lhs.enabled && !rhs.enabled
            }
            return lhs.displayName.localizedCaseInsensitiveCompare(rhs.displayName) == .orderedAscending
        }
        loadedSessionID = sessionID
    }

    @MainActor
    private func refresh() async {
        guard let sessionID = access.sessionID else { return }
        if contentSessionID != sessionID {
            clearBackendContent()
            contentSessionID = sessionID
        }
        requestGeneration += 1
        let generation = requestGeneration
        isLoading = false
        nextOffset = 0
        reachedEnd = false
        await loadPage(offset: 0, generation: generation, replacing: true)
    }

    @MainActor
    private func loadNextPage() async {
        guard !isLoading, !reachedEnd else { return }
        await loadPage(offset: nextOffset, generation: requestGeneration, replacing: false)
    }

    @MainActor
    private func loadPage(offset: Int, generation: Int, replacing: Bool) async {
        guard access.signedIn, !isLoading else { return }
        let sessionID = access.sessionID
        isLoading = true
        loadFailed = false
        defer {
            if requestGeneration == generation {
                isLoading = false
            }
        }

        guard let url = offersURL(offset: offset) else {
            loadFailed = true
            return
        }

        do {
            let (data, response) = try await access.data(for: URLRequest(url: url))
            guard requestGeneration == generation, access.sessionID == sessionID, !Task.isCancelled else { return }
            guard (200...299).contains(response.statusCode),
                  let payload = String(data: data, encoding: .utf8),
                  let decoded = OfferDecoder.shared.decodeJsonOrNull(payload: payload) else {
                if requestGeneration == generation {
                    loadFailed = true
                }
                return
            }

            if replacing {
                offers = decoded
            } else {
                let existingIds = Set(offers.map(\.id))
                offers.append(contentsOf: decoded.filter { !existingIds.contains($0.id) })
            }
            nextOffset = offset + decoded.count
            reachedEnd = decoded.count < Self.pageSize
        } catch {
            if requestGeneration == generation, access.sessionID == sessionID, !Task.isCancelled {
                loadFailed = true
            }
        }
    }

    private func offersURL(offset: Int) -> URL? {
        var components = URLComponents(
            url: AppConfiguration.backendBaseURL.appendingPathComponent("offers"),
            resolvingAgainstBaseURL: false
        )
        var items = [
            URLQueryItem(name: "sort", value: filters.sort.backendValue),
            URLQueryItem(name: "limit", value: String(Self.pageSize)),
            URLQueryItem(name: "offset", value: String(offset)),
        ]
        let trimmedQuery = query.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmedQuery.isEmpty {
            items.append(URLQueryItem(name: "query", value: trimmedQuery))
        }
        if let region = region.queryValue {
            items.append(URLQueryItem(name: "regions", value: region))
        }
        if let minYear = filters.minYear {
            items.append(URLQueryItem(name: "minYear", value: String(minYear)))
        }
        if let maxYear = filters.maxYear {
            items.append(URLQueryItem(name: "maxYear", value: String(maxYear)))
        }
        if let maxMileageKm = filters.maxMileageKm {
            items.append(URLQueryItem(name: "maxMileageKm", value: String(maxMileageKm)))
        }
        if !filters.fuelTypes.isEmpty {
            items.append(
                URLQueryItem(name: "fuelTypes", value: filters.fuelTypes.sorted().joined(separator: ","))
            )
        }
        if !filters.transmissions.isEmpty {
            items.append(
                URLQueryItem(
                    name: "transmissions",
                    value: filters.transmissions.sorted().joined(separator: ",")
                )
            )
        }
        if !filters.sourceIds.isEmpty {
            items.append(
                URLQueryItem(name: "sources", value: filters.sourceIds.sorted().joined(separator: ","))
            )
        }
        components?.queryItems = items
        return components?.url
    }
}

private struct OfferRow: View {
    let offer: CarOffer

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            OfferImageView(urlString: offer.thumbnailUrl)
                .frame(width: 96, height: 76)
                .clipShape(RoundedRectangle(cornerRadius: 10))

            VStack(alignment: .leading, spacing: 5) {
                Text(offer.title)
                    .font(.headline)
                    .lineLimit(2)

                Text(
                    offer.price.amount,
                    format: .currency(code: offer.price.currency.name).precision(.fractionLength(0))
                )
                .font(.subheadline.weight(.semibold))

                Text(metadata)
                    .font(.footnote)
                    .foregroundStyle(.secondary)

                HStack(spacing: 8) {
                    if let location = offer.location, !location.isEmpty {
                        Text(location)
                            .lineLimit(1)
                    }
                    Text(regionBadge)
                        .font(.caption2.weight(.semibold))
                        .padding(.horizontal, 6)
                        .padding(.vertical, 2)
                        .background(.secondary.opacity(0.15), in: Capsule())
                }
                .font(.footnote)
                .foregroundStyle(.secondary)

                if let listingCount = offer.listingCount?.intValue, listingCount > 1 {
                    HStack(spacing: 3) {
                        Text(verbatim: "\(listingCount)×")
                        Text("Marketplaces")
                    }
                    .font(.caption)
                    .foregroundStyle(.secondary)
                }
            }
        }
        .padding(.vertical, 4)
    }

    private var metadata: String {
        let year = offer.year.map { String($0.intValue) } ?? "—"
        let mileage = offer.mileageKm.map { "\(Int($0.intValue).formatted()) km" } ?? "—"
        return "\(year) · \(mileage)"
    }

    private var regionBadge: String {
        switch offer.region.name {
        case "POLAND": "PL"
        case "EUROPE": "EU"
        case "USA": "USA"
        default: offer.region.name
        }
    }
}

#Preview {
    ListingsView().environmentObject(BackendAccess())
}
