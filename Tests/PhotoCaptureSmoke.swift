// From the repository root on macOS:
// xcrun swiftc -parse-as-library LeqiAssistant/PhotoCaptureChecks.swift Tests/PhotoCaptureSmoke.swift -o /tmp/leqi-check && /tmp/leqi-check
import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

@main
struct PhotoCaptureSmoke {
    static func fixture(dot: Bool, type: UTType = .png, transparent: Bool = false) -> Data {
        let ctx = CGContext(data: nil, width: 480, height: 380, bitsPerComponent: 8, bytesPerRow: 1920,
                            space: CGColorSpaceCreateDeviceRGB(),
                            bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
        ctx.setFillColor(gray: 0, alpha: transparent ? 0 : 1)
        ctx.fill(CGRect(x: 0, y: 0, width: 480, height: 380))
        if dot {
            ctx.setFillColor(red: 0, green: 0.04, blue: 0, alpha: 1)
            ctx.fill(CGRect(x: 479, y: 379, width: 1, height: 1))
        }
        let bytes = NSMutableData()
        let dest = CGImageDestinationCreateWithData(bytes, type.identifier as CFString, 1, nil)!
        CGImageDestinationAddImage(dest, ctx.makeImage()!, nil)
        precondition(CGImageDestinationFinalize(dest))
        return bytes as Data
    }

    @MainActor static func main() async {
        let visible = fixture(dot: true)
        precondition(DisplayScreenshot.inspect(visible) == .visible)
        precondition(DisplayScreenshot.inspect(fixture(dot: false)) == .black)
        precondition(DisplayScreenshot.inspect(fixture(dot: false, transparent: true)) == .black)
        precondition(DisplayScreenshot.inspect(fixture(dot: true, type: .jpeg)) == .invalid)
        precondition(DisplayScreenshot.inspect(visible.prefix(24)) == .invalid)
        precondition(DisplayScreenshot.inspect(Data()) == .invalid)

        var retry = PreviewWakeRetry()
        precondition(retry.consume(hasFrame: false, shotNumber: 0))
        precondition(!retry.consume(hasFrame: false, shotNumber: 0))
        retry = PreviewWakeRetry()
        precondition(!retry.consume(hasFrame: true, shotNumber: 0))
        precondition(!retry.consume(hasFrame: false, shotNumber: 1))

        var shots = 0
        var woke = false
        let first = await NativeShutter.request(settle: .zero, wake: { callback in
            woke = true
            callback(true)
            callback(true)
        }, connected: { true }, shoot: {
            precondition(woke)
            shots += 1
        })
        precondition(first != nil && shots == 1)

        var late: (@Sendable (Bool) -> Void)?
        let fallback = await NativeShutter.request(timeout: .milliseconds(10), wake: { late = $0 },
                                                  connected: { true }, shoot: { shots += 1 })
        late?(true)
        await Task.yield()
        precondition(fallback != nil && shots == 2)
        let nativeOnly = await NativeShutter.request(wake: { $0(false) }, connected: { true },
                                                    shoot: { shots += 1 })
        precondition(nativeOnly != nil && shots == 3)

        var connected = true
        let lost = await NativeShutter.request(settle: .zero, wake: { callback in
            connected = false
            callback(true)
        }, connected: { connected }, shoot: { shots += 1 })
        precondition(lost == nil && shots == 3)
        let cancelled = Task { @MainActor in
            await NativeShutter.request(wake: { _ in }, connected: { true }, shoot: { shots += 1 })
        }
        await Task.yield()
        cancelled.cancel()
        let result = await cancelled.value
        precondition(result == nil && shots == 3)
        print("PASS: screenshots, preview startup retry and single shutter dispatch")
    }
}
