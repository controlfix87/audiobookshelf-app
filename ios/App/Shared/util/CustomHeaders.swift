//
//  CustomHeaders.swift
//  App
//

import Foundation
import RealmSwift

/// Custom HTTP headers of the saved server connections. They are added only to requests sent to that server.
/// Sessions with a redirect callback also use `redirected`, so that a redirect to another host does not receive them.
enum CustomHeaders {
    // Same list as the web and Android apps. Compared in lower case.
    private static let reservedNames: Set<String> = [
        "authorization", "host", "content-length", "content-type", "range", "connection",
        "transfer-encoding", "x-refresh-token", "user-agent", "accept-encoding",
    ]

    private static let tokenSymbols: Set<Character> = ["!", "#", "$", "%", "&", "'", "*", "+", "-", ".", "^", "_", "`", "|", "~"]

    /// Keeps only entries that HTTP accepts: a token name that is not reserved, and a printable ASCII value.
    /// Invalid entries are dropped, and their values are never logged.
    static func sanitize(_ headers: [String: String]) -> [String: String] {
        var result: [String: String] = [:]
        for (name, value) in headers {
            guard isTokenName(name), !reservedNames.contains(name.lowercased()), isValidValue(value) else { continue }
            result[name] = value
        }
        return result
    }

    static func encode(_ headers: [String: String]) -> String {
        guard !headers.isEmpty, let data = try? JSONEncoder().encode(headers) else { return "" }
        return String(data: data, encoding: .utf8) ?? ""
    }

    static func decode(_ json: String) -> [String: String] {
        guard !json.isEmpty, let data = json.data(using: .utf8),
              let headers = try? JSONDecoder().decode([String: String].self, from: data) else { return [:] }
        return headers
    }

    /// True when the URL is on the server address: same scheme, host and port, and a path under the server's base path.
    static func isUrl(_ url: URL, onServer address: String) -> Bool {
        guard isHttp(url), let server = URL(string: address), isHttp(server) else { return false }
        guard !hasParentSegment(url) else { return false }
        guard url.scheme?.lowercased() == server.scheme?.lowercased() else { return false }
        guard let urlHost = url.host?.lowercased(), urlHost == server.host?.lowercased() else { return false }
        guard port(of: url) == port(of: server) else { return false }

        var base = server.path
        while base.hasSuffix("/") { base.removeLast() }
        if base.isEmpty { return true }
        return url.path == base || url.path.hasPrefix(base + "/")
    }

    /// The headers of the saved server that the URL belongs to. The active server is checked first, then the others in index order.
    static func forUrl(_ url: URL) -> [String: String] {
        return owningServer(for: url)?.headers ?? [:]
    }

    /// Adds the server's custom headers to the request. A header the app already set on the request wins.
    static func apply(to request: inout URLRequest) {
        guard let url = request.url else { return }
        for (name, value) in forUrl(url) where request.value(forHTTPHeaderField: name) == nil {
            request.setValue(value, forHTTPHeaderField: name)
            // A Cookie header set by the server's headers is the only cookie source for the request
            if name.lowercased() == "cookie" {
                request.httpShouldHandleCookies = false
            }
        }
    }

    /// Prepares the request for a redirect. Custom headers of the original server are dropped unless the new URL is
    /// on that same server, and credentials are dropped when the redirect leaves the server.
    static func redirected(_ request: URLRequest, from original: URLRequest?) -> URLRequest {
        var result = request
        guard let originalUrl = original?.url, let server = owningServer(for: originalUrl) else {
            apply(to: &result)
            return result
        }

        for (name, value) in server.headers {
            let lower = name.lowercased()
            removeHeaders(from: &result) { headerName, headerValue in
                headerName == lower && headerValue == value
            }
        }

        let staysOnServer = request.url.map { isUrl($0, onServer: server.address) } ?? false
        if !staysOnServer {
            removeHeaders(from: &result) { headerName, _ in
                headerName == "authorization" || headerName == "x-refresh-token"
            }
        }

        apply(to: &result)
        return result
    }

    // MARK: - Private

    /// The saved server a URL belongs to, copied to plain values so that no Realm object leaves the pool.
    private static func owningServer(for url: URL) -> (address: String, headers: [String: String])? {
        guard isHttp(url) else { return nil }

        return autoreleasepool { () -> (address: String, headers: [String: String])? in
            do {
                let realm = try Realm()
                let activeIndex = realm.objects(ServerConnectionConfigActiveIndex.self).first?.index
                let configs = realm.objects(ServerConnectionConfig.self).sorted(by: { $0.index < $1.index })

                let active = configs.filter { $0.index == activeIndex }
                let others = configs.filter { $0.index != activeIndex }

                for config in active + others where isUrl(url, onServer: config.address) {
                    return (address: config.address, headers: sanitize(decode(config.customHeadersJson)))
                }
                return nil
            } catch {
                return nil
            }
        }
    }

    private static func removeHeaders(from request: inout URLRequest, where shouldRemove: (String, String) -> Bool) {
        let names = (request.allHTTPHeaderFields ?? [:]).filter { shouldRemove($0.key.lowercased(), $0.value) }.map { $0.key }
        for name in names {
            request.setValue(nil, forHTTPHeaderField: name)
        }
    }

    private static func isTokenName(_ name: String) -> Bool {
        return !name.isEmpty && name.allSatisfy { char in
            char.isASCII && (char.isLetter || char.isNumber || tokenSymbols.contains(char))
        }
    }

    private static func isValidValue(_ value: String) -> Bool {
        return !value.isEmpty && value.unicodeScalars.allSatisfy { scalar in
            (scalar.value >= 0x20 && scalar.value <= 0x7E) || scalar.value == 0x09
        }
    }

    private static func isHttp(_ url: URL) -> Bool {
        let scheme = url.scheme?.lowercased()
        return scheme == "http" || scheme == "https"
    }

    private static func port(of url: URL) -> Int {
        if let port = url.port { return port }
        return url.scheme?.lowercased() == "https" ? 443 : 80
    }

    private static func hasParentSegment(_ url: URL) -> Bool {
        return url.path.split(separator: "/").contains("..")
    }
}
