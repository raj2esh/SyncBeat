import Network

/// Bonjour discovery/advertisement for `_syncbeat._tcp` (same TXT keys as Android NSD: rid, rn, hn, v). UNVERIFIED (no Mac available).
final class BonjourDiscovery {
    struct Room: Hashable { let roomId, roomName, hostName: String; let endpoint: NWEndpoint }
    private var browser: NWBrowser?
    private var listener: NWListener?
    var onRooms: (([Room]) -> Void)?

    func startBrowsing() {
        let b = NWBrowser(for: .bonjourWithTXTRecord(type: "_syncbeat._tcp", domain: nil), using: .tcp)
        b.browseResultsChangedHandler = { [weak self] results, _ in
            let rooms = results.compactMap { r -> Room? in
                guard case let .bonjour(txt) = r.metadata, let rid = txt["rid"] else { return nil }
                return Room(roomId: rid, roomName: txt["rn"] ?? "Room", hostName: txt["hn"] ?? "Host", endpoint: r.endpoint)
            }
            self?.onRooms?(rooms)
        }
        b.start(queue: .main); browser = b
    }

    func advertise(roomId: String, roomName: String, hostName: String, port: UInt16) throws {
        let l = try NWListener(using: .tcp, on: NWEndpoint.Port(rawValue: port)!)
        var txt = NWTXTRecord(); txt["rid"] = roomId; txt["rn"] = roomName; txt["hn"] = hostName; txt["v"] = "1"
        l.service = NWListener.Service(name: "SyncBeat-" + roomId.prefix(6), type: "_syncbeat._tcp", txtRecord: txt)
        l.newConnectionHandler = { _ in /* the shared Kotlin HostSession owns the socket; the listener here is only for advertisement */ }
        l.start(queue: .main); listener = l
    }
    func stop() { browser?.cancel(); listener?.cancel() }
}
