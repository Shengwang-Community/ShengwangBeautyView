import Foundation
import CoreMedia
import AgoraRtcKit

enum YUVFileFormat: String {
    case i420 = "I420"
    case nv12 = "NV12"
}

struct YUVSourceConfiguration {
    let fileURL: URL
    let width: Int
    let height: Int
    let fps: Int
    let format: YUVFileFormat
}

/// Reads raw YUV420 frames and pushes them as an Agora external video source.
final class YUVFileVideoSource {
    private let engine: AgoraRtcEngineKit
    private let configuration: YUVSourceConfiguration
    private let queue = DispatchQueue(label: "shengwang.beauty.yuv-source")
    private var timer: DispatchSourceTimer?
    private var fileHandle: FileHandle?
    private var frameIndex: Int64 = 0

    init(engine: AgoraRtcEngineKit, configuration: YUVSourceConfiguration) {
        self.engine = engine
        self.configuration = configuration
    }

    func start() {
        queue.async { [weak self] in
            guard let self, self.timer == nil else { return }
            do {
                self.fileHandle = try FileHandle(forReadingFrom: self.configuration.fileURL)
            } catch {
                print("[YUV] Unable to open source: \(error)")
                return
            }
            let timer = DispatchSource.makeTimerSource(queue: self.queue)
            let interval = DispatchTimeInterval.milliseconds(max(1, 1000 / self.configuration.fps))
            timer.schedule(deadline: .now(), repeating: interval, leeway: .milliseconds(1))
            timer.setEventHandler { [weak self] in self?.pushNextFrame() }
            self.timer = timer
            timer.resume()
        }
    }

    func stop() {
        queue.sync {
            timer?.setEventHandler {}
            timer?.cancel()
            timer = nil
            try? fileHandle?.close()
            fileHandle = nil
        }
    }

    private func pushNextFrame() {
        guard let fileHandle else { return }
        let frameLength = configuration.width * configuration.height * 3 / 2
        var data = fileHandle.readData(ofLength: frameLength)
        if data.count != frameLength {
            do {
                try fileHandle.seek(toOffset: 0)
            } catch {
                print("[YUV] Unable to rewind source: \(error)")
                return
            }
            frameIndex = 0
            data = fileHandle.readData(ofLength: frameLength)
        }
        guard data.count == frameLength else {
            print("[YUV] Source frame is incomplete: \(data.count)/\(frameLength)")
            return
        }

        let frame = AgoraVideoFrame()
        // AgoraVideoFormatI420 = 1, AgoraVideoFormatNV12 = 8.
        frame.format = configuration.format == .i420 ? 1 : 8
        frame.dataBuf = data
        frame.strideInPixels = Int32(configuration.width)
        frame.height = Int32(configuration.height)
        frame.rotation = 0
        frame.time = CMTime(value: frameIndex * 1000 / Int64(configuration.fps), timescale: 1000)
        frameIndex += 1
        if !engine.pushExternalVideoFrame(frame) {
            print("[YUV] Agora rejected an external frame")
        }
    }
}
