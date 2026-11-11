import AVFoundation

/// iOS playback port. Unlike Android, AVAudioPlayerNode can start a buffer at a precise HOST TIME (mach absolute time), which is the best
/// available primitive for a coordinated start. UNVERIFIED: written without a Mac; mirror of the shared `PlayerPort` contract.
final class AVAudioEnginePort {
    private let engine = AVAudioEngine(), node = AVAudioPlayerNode()
    private var file: AVAudioFile?
    private(set) var loadedTrackId: String?
    var onLevel: ((Float) -> Void)?
    var calibrationSeconds: Double = 0   // per-device acoustic calibration, same meaning as Android

    init() {
        engine.attach(node); engine.connect(node, to: engine.mainMixerNode, format: nil)
        engine.mainMixerNode.installTap(onBus: 0, bufferSize: 1024, format: nil) { [weak self] buf, _ in
            guard let ch = buf.floatChannelData?[0] else { return }
            var sum: Float = 0; for i in 0..<Int(buf.frameLength) { sum += ch[i] * ch[i] }
            self?.onLevel?(min(1, sqrt(sum / Float(max(1, buf.frameLength))) * 3))
        }
    }

    func prepare(url: URL, trackId: String) throws {
        try AVAudioSession.sharedInstance().setCategory(.playback, mode: .default); try AVAudioSession.sharedInstance().setActive(true)
        file = try AVAudioFile(forReading: url); loadedTrackId = trackId
        if !engine.isRunning { try engine.start() }
    }

    /// Make `positionSeconds` audible at the given mach host time (seconds on the monotonic clock the sync engine uses).
    func startAt(hostTimeSeconds: Double, positionSeconds: Double) {
        guard let f = file else { return }
        node.stop()
        let sr = f.processingFormat.sampleRate
        let startFrame = AVAudioFramePosition(positionSeconds * sr), frames = AVAudioFrameCount(max(0, f.length - startFrame))
        node.scheduleSegment(f, startingFrame: startFrame, frameCount: frames, at: nil, completionHandler: nil)
        let when = AVAudioTime(hostTime: AVAudioTime.hostTime(forSeconds: hostTimeSeconds - f.processingFormat.sampleRate.reciprocal * 0 - engine.outputNode.presentationLatency - calibrationSeconds))
        node.play(at: when)
    }

    func pause() { node.pause() }
    func stop() { node.stop(); engine.mainMixerNode.removeTap(onBus: 0) }
    var outputLatencySeconds: Double { AVAudioSession.sharedInstance().outputLatency }
    func audiblePositionSeconds() -> Double? {
        guard let nt = node.lastRenderTime, let pt = node.playerTime(forNodeTime: nt), node.isPlaying else { return nil }
        return Double(pt.sampleTime) / pt.sampleRate - outputLatencySeconds - calibrationSeconds
    }
}
private extension Double { var reciprocal: Double { 1 / self } }
