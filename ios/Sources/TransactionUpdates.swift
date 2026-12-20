import Foundation
import PamNative

/// Fans store updates out to every PHP listener. Updates that arrive before
/// the first listener are kept (the last `backlogLimit`) for it, as a
/// WatchChannel keeps unread values.
final class TransactionUpdates: @unchecked Sendable {
    private static let backlogLimit = 4

    private let lock = NSLock()
    private var channels: [Int: WatchChannel] = [:]
    private var order: [Int] = []
    private var backlog: [Data] = []
    private var nextId = 1
    private var closed = false

    func watch() -> Int {
        let channel = WatchChannel()
        lock.lock()
        let id = nextId
        nextId += 1
        let pending = backlog
        backlog.removeAll()
        let isClosed = closed
        if !isClosed {
            channels[id] = channel
            order.append(id)
        }
        lock.unlock()
        if isClosed {
            channel.close()
        }
        pending.forEach(channel.offer)
        return id
    }

    func next(_ id: Int, _ completion: @escaping ModuleCompletion) {
        lock.lock()
        let channel = channels[id]
        lock.unlock()
        guard let channel else {
            completion(.failure, Data("Observation is closed".utf8))
            return
        }
        channel.next(completion)
    }

    func stop(_ id: Int) {
        lock.lock()
        let channel = channels.removeValue(forKey: id)
        order.removeAll { $0 == id }
        lock.unlock()
        channel?.close()
    }

    func offer(_ payload: Data) {
        lock.lock()
        if closed {
            lock.unlock()
            return
        }
        if channels.isEmpty {
            if backlog.count >= Self.backlogLimit {
                backlog.removeFirst()
            }
            backlog.append(payload)
        }
        let targets = order.compactMap { channels[$0] }
        lock.unlock()
        targets.forEach { $0.offer(payload) }
    }

    func close() {
        lock.lock()
        closed = true
        backlog.removeAll()
        let targets = order.compactMap { channels[$0] }
        channels.removeAll()
        order.removeAll()
        lock.unlock()
        targets.forEach { $0.close() }
    }
}
