import SwiftUI
import UIKit

struct OfferImageView: View {
    let urlString: String?

    private var imageURL: URL? {
        guard let urlString else { return nil }
        if urlString.hasPrefix("/images/") {
            return URL(string: urlString, relativeTo: AppConfiguration.backendBaseURL)?.absoluteURL
        }
        guard let url = URL(string: urlString), let scheme = url.scheme,
              scheme == "https" || scheme == "http" else { return nil }
        return url
    }

    var body: some View {
        if let url = imageURL, BackendAccess.owns(url) {
            ProtectedOfferImage(url: url)
        } else {
            AsyncImage(url: imageURL) { phase in
                if case .success(let image) = phase {
                    image.resizable().scaledToFill()
                } else {
                    OfferImagePlaceholder()
                }
            }
        }
    }
}

private struct ProtectedOfferImage: View {
    @EnvironmentObject private var access: BackendAccess
    @State private var image: UIImage?
    let url: URL

    private struct LoadKey: Equatable {
        let url: URL
        let sessionID: UUID?
    }

    var body: some View {
        Group {
            if let image {
                Image(uiImage: image).resizable().scaledToFill()
            } else {
                OfferImagePlaceholder()
            }
        }
        .task(id: LoadKey(url: url, sessionID: access.sessionID)) {
            image = nil
            let sessionID = access.sessionID
            guard sessionID != nil else { return }
            if let (data, response) = try? await access.data(for: URLRequest(url: url)),
               (200...299).contains(response.statusCode), access.sessionID == sessionID, !Task.isCancelled {
                image = UIImage(data: data)
            }
        }
    }
}

private struct OfferImagePlaceholder: View {
    var body: some View {
        ZStack {
            Color.secondary.opacity(0.12)
            Image(systemName: "car.side")
                .font(.title2)
                .foregroundStyle(.secondary)
        }
    }
}
