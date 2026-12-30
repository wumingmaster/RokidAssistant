import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

enum DisplayScreenshot {
    enum State { case invalid, black, visible }

    static func inspect(_ data: Data) -> State {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              CGImageSourceGetType(source) as String? == UTType.png.identifier,
              CGImageSourceGetCount(source) == 1,
              CGImageSourceGetStatus(source) == .statusComplete,
              let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let width = properties[kCGImagePropertyPixelWidth] as? Int,
              let height = properties[kCGImagePropertyPixelHeight] as? Int,
              width > 0, height > 0, width <= 4096, height <= 4096, width * height <= 4096 * 2160,
              let image = CGImageSourceCreateImageAtIndex(source, 0, nil),
              image.width == width, image.height == height else { return .invalid }

        // Premultiplied RGBA ignores hidden RGB under transparent pixels. Even one dim
        // status dot is a valid display, so never threshold the average brightness.
        let format = CGBitmapInfo.byteOrder32Big.rawValue | CGImageAlphaInfo.premultipliedLast.rawValue
        guard let context = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8,
                                      bytesPerRow: width * 4, space: CGColorSpaceCreateDeviceRGB(),
                                      bitmapInfo: format) else { return .invalid }
        context.setBlendMode(.copy)
        context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
        guard let data = context.data, CGImageSourceGetStatusAtIndex(source, 0) == .statusComplete else {
            return .invalid
        }
        let pixels = UnsafeRawBufferPointer(start: data, count: width * height * 4)
        return withExtendedLifetime(context) {
            for i in stride(from: 0, to: pixels.count, by: 4) {
                if pixels[i] | pixels[i + 1] | pixels[i + 2] != 0 { return .visible }
            }
            return .black
        }
    }
}

struct PreviewWakeRetry {
    private var available = true

    mutating func consume(hasFrame: Bool, shotNumber: Int) -> Bool {
        guard available, !hasFrame, shotNumber == 0 else { return false }
        available = false
        return true
    }
}

@MainActor
enum NativeShutter {
    // The native shutter also works without a companion. A missing launch callback
    // must not block it forever, and a late callback must never fire a second shot.
    static func request(
        timeout: Duration = .seconds(2),
        settle: Duration = .milliseconds(350),
        wake: (@escaping @Sendable (Bool) -> Void) -> Void,
        connected: () -> Bool,
        shoot: () -> Void
    ) async -> Int64? {
        guard !Task.isCancelled, connected() else { return nil }
        let replies = AsyncStream<Bool>.makeStream(bufferingPolicy: .bufferingOldest(1))
        let continuation = replies.continuation
        let timer = Task {
            do { try await Task.sleep(for: timeout) } catch { return }
            continuation.finish()
        }
        wake { success in
            continuation.yield(success)
            continuation.finish()
        }
        var iterator = replies.stream.makeAsyncIterator()
        let launched = await iterator.next()
        timer.cancel()
        if launched == true {
            do { try await Task.sleep(for: settle) } catch { return nil }
        }
        guard !Task.isCancelled, connected() else { return nil }
        let timestamp = Int64(Date().timeIntervalSince1970 * 1000)
        shoot()
        return timestamp
    }
}
