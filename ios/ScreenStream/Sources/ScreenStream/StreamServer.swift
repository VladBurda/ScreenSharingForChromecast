import Foundation
import Network

/// A small HTTP server that hands the stream to the TV box.
///
/// The screen is visible to whoever can read the stream, so the URL contains a secret that is
/// new for every session and only goes to the chosen box.
public final class StreamServer: @unchecked Sendable {
    private static let maxConnections = 32
    private static let maxRequest = 64 * 1024
    private static let idleSeconds = 30.0
    private static let contentTypes = [
        "m3u8": "application/x-mpegURL", "mp4": "video/mp4", "m4s": "video/iso.segment",
    ]

    private let queue = DispatchQueue(label: "hls-server", qos: .userInitiated)
    private let token = (0..<16).map { _ in String(format: "%02x", UInt8.random(in: 0...255)) }.joined()
    private let file: @Sendable (String) -> Data?
    private let listener: NWListener
    private var clients: [ObjectIdentifier: Client] = [:]

    public init(file: @escaping @Sendable (String) -> Data?) throws {
        self.file = file
        let options = NWProtocolTCP.Options()
        options.noDelay = true
        let parameters = NWParameters(tls: nil, tcp: options)
        parameters.prohibitedInterfaceTypes = [.cellular]
        listener = try NWListener(using: parameters)
    }

    public func start() async throws {
        let states = AsyncStream<NWListener.State> { continuation in
            listener.stateUpdateHandler = { continuation.yield($0) }
        }
        listener.newConnectionHandler = { [weak self] in self?.accept($0) }
        listener.start(queue: queue)
        for await state in states {
            switch state {
            case .ready: return
            case .waiting(let error), .failed(let error): throw StreamError.server(error.localizedDescription)
            case .cancelled: throw CancellationError()
            default: continue
            }
        }
        throw CancellationError()
    }

    /// `host` is the address of this device as the TV box sees it.
    public func url(host: String, file name: String) -> URL? {
        guard let port = listener.port else { return nil }
        // An IPv6 address needs brackets, and its zone means nothing to the TV box.
        let address = host.prefix { $0 != "%" }
        let shown = address.contains(":") ? "[\(address)]" : String(address)
        return URL(string: "http://\(shown):\(port.rawValue)/\(token)/\(name)")
    }

    public func stop() {
        listener.cancel()
        queue.async {
            self.clients.values.forEach { $0.connection.cancel() }
            self.clients = [:]
        }
    }

    private final class Client {
        let connection: NWConnection
        var received = Data()
        var timeout: DispatchWorkItem?

        init(_ connection: NWConnection) { self.connection = connection }
    }

    private func accept(_ connection: NWConnection) {
        guard clients.count < Self.maxConnections else { return connection.cancel() }
        let client = Client(connection)
        clients[ObjectIdentifier(client)] = client
        connection.start(queue: queue)
        read(client)
    }

    private func close(_ client: Client) {
        client.timeout?.cancel()
        client.connection.cancel()
        clients[ObjectIdentifier(client)] = nil
    }

    private func read(_ client: Client) {
        if let end = client.received.range(of: Data("\r\n\r\n".utf8)) {
            let request = String(decoding: client.received[..<end.lowerBound], as: UTF8.self)
            client.received = Data(client.received[end.upperBound...])
            return answer(client, request)
        }
        guard client.received.count < Self.maxRequest else { return close(client) }
        client.timeout?.cancel()
        let timeout = DispatchWorkItem { [weak self, weak client] in client.map { self?.close($0) } }
        client.timeout = timeout
        queue.asyncAfter(deadline: .now() + Self.idleSeconds, execute: timeout)
        client.connection.receive(minimumIncompleteLength: 1, maximumLength: Self.maxRequest) {
            [weak self] data, _, complete, error in
            guard let self else { return }
            client.received.append(data ?? Data())
            if error != nil || (complete && (data ?? Data()).isEmpty) { return close(client) }
            read(client)
        }
    }

    private func answer(_ client: Client, _ request: String) {
        client.timeout?.cancel()
        let lines = request.components(separatedBy: "\r\n")
        let last = lines.dropFirst().contains {
            $0.replacingOccurrences(of: " ", with: "").lowercased() == "connection:close"
        }
        client.connection.send(
            content: respond(lines[0]),
            completion: .contentProcessed { [weak self] error in
                if error != nil || last { self?.close(client) } else { self?.read(client) }
            })
    }

    private func respond(_ request: String) -> Data {
        let parts = request.split(separator: " ")
        guard parts.count >= 2 else { return head("400 Bad Request", "Content-Length: 0") }
        if parts[0] == "OPTIONS" {
            return head(
                "204 No Content", "Access-Control-Allow-Methods: GET, HEAD, OPTIONS",
                "Access-Control-Allow-Headers: *")
        }
        guard parts[0] == "GET" || parts[0] == "HEAD" else {
            return head("405 Method Not Allowed", "Content-Length: 0")
        }
        let path = parts[1].prefix { $0 != "?" }
        let folder = "/\(token)/"
        guard path.hasPrefix(folder), let body = file(String(path.dropFirst(folder.count))) else {
            return head("404 Not Found", "Content-Length: 0")
        }
        let type = Self.contentTypes[String(path.split(separator: ".").last ?? "")]
        let head = head(
            "200 OK", "Content-Type: \(type ?? "application/octet-stream")",
            "Content-Length: \(body.count)", "Cache-Control: no-store")
        return parts[0] == "HEAD" ? head : head + body
    }

    /// The Cast receiver is a web page and may read the stream only with the CORS header.
    private func head(_ status: String, _ headers: String...) -> Data {
        let lines = ["HTTP/1.1 \(status)", "Access-Control-Allow-Origin: *"] + headers
        return Data((lines.joined(separator: "\r\n") + "\r\n\r\n").utf8)
    }
}

/// The address of this device on the network that leads to `host`.
public func localAddress(toward host: String) -> String? {
    var hints = addrinfo()
    hints.ai_flags = AI_NUMERICHOST
    hints.ai_socktype = SOCK_DGRAM
    var found: UnsafeMutablePointer<addrinfo>?
    guard getaddrinfo(host, "9", &hints, &found) == 0, let target = found else { return nil }
    defer { freeaddrinfo(found) }
    let handle = socket(target.pointee.ai_family, SOCK_DGRAM, 0)
    guard handle >= 0 else { return nil }
    defer { close(handle) }
    // UDP: this picks a route and sends nothing.
    guard connect(handle, target.pointee.ai_addr, target.pointee.ai_addrlen) == 0 else { return nil }
    var address = sockaddr_storage()
    var length = socklen_t(MemoryLayout<sockaddr_storage>.size)
    var text = [CChar](repeating: 0, count: Int(NI_MAXHOST))
    return withUnsafeMutablePointer(to: &address) { storage in
        storage.withMemoryRebound(to: sockaddr.self, capacity: 1) {
            guard getsockname(handle, $0, &length) == 0,
                getnameinfo($0, length, &text, socklen_t(text.count), nil, 0, NI_NUMERICHOST) == 0
            else { return nil }
            return String(cString: text)
        }
    }
}
