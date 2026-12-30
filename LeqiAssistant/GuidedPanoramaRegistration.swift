import CoreGraphics
import Foundation

nonisolated struct GuidedPanoramaRegistration {
    struct Match {
        let angle: Float
        let shiftY: Float
        let score: Double
    }

    struct Loop {
        let focal: Float
        let matches: [Match]
    }

    private struct Gray {
        let width = 96
        let height: Int
        let bytes: [UInt8]

        init?(_ image: CGImage) {
            let h = Int((96 * Double(image.height) / Double(image.width)).rounded())
            guard h >= 8, h <= 384 else { return nil }
            var bytes = [UInt8](repeating: 0, count: 96 * h)
            let success = bytes.withUnsafeMutableBytes { buffer -> Bool in
                guard let context = CGContext(data: buffer.baseAddress, width: 96, height: h, bitsPerComponent: 8,
                    bytesPerRow: 96, space: CGColorSpaceCreateDeviceGray(),
                    bitmapInfo: CGImageAlphaInfo.none.rawValue) else { return false }
                context.interpolationQuality = .medium
                context.draw(image, in: CGRect(x: 0, y: 0, width: 96, height: h))
                return true
            }
            guard success else { return nil }
            height = h
            self.bytes = bytes
        }
    }

    func match(_ images: [CGImage]) throws -> Loop {
        let frames = images.compactMap(Gray.init)
        guard frames.count == 13 else { throw GuidedPanorama.Failure.shape }
        let directionTrials: [Float] = [1, -1]
        let calibrationPairs = [0, 4, 8]
        var bestScore = -Double.infinity
        var bestFocal: Float = 0
        var direction: Float = 0
        for candidate in stride(from: Float(38), through: 104, by: 4) {
            try Task.checkCancellation()
            for sign in directionTrials {
                let quality = calibrationPairs.reduce(0.0) { sum, index in
                    sum + bestMatch(frames[index], frames[index + 1], focal: candidate, direction: sign, fine: false).score
                }
                if quality > bestScore {
                    bestScore = quality
                    bestFocal = candidate
                    direction = sign
                }
            }
        }
        let scale = Float(images[0].width) / Float(frames[0].width)
        var matches: [Match] = []
        for index in 0 ..< 12 {
            try Task.checkCancellation()
            let pair = bestMatch(frames[index], frames[index + 1], focal: bestFocal, direction: direction, fine: true)
            guard pair.score >= 0.80 else { throw GuidedPanorama.Failure.noMatch(index + 1) }
            matches.append(Match(angle: pair.angle, shiftY: pair.shiftY * scale, score: pair.score))
        }
        return Loop(focal: bestFocal * scale, matches: matches)
    }

    private func bestMatch(_ a: Gray, _ b: Gray, focal: Float, direction: Float, fine: Bool) -> Match {
        var best = Match(angle: 0, shiftY: 0, score: -1)
        let angles = fine ? stride(from: Float(18), through: 42, by: 1) : stride(from: Float(20), through: 40, by: 5)
        let shift = max(2, min(12, a.height / 12))
        let shifts = fine ? Array(stride(from: -shift, through: shift, by: 2)) : [-shift / 2, 0, shift / 2]
        for degrees in angles {
            let angle = direction * degrees * .pi / 180
            for dy in shifts {
                let score = correlation(a, b, focal: focal, angle: angle, shiftY: Float(dy), strideBy: fine ? 3 : 5)
                if score > best.score { best = Match(angle: angle, shiftY: Float(dy), score: score) }
            }
        }
        return best
    }

    private func correlation(_ a: Gray, _ b: Gray, focal: Float, angle: Float, shiftY: Float, strideBy: Int) -> Double {
        guard a.width == b.width, a.height == b.height, a.bytes.count == b.bytes.count else { return -1 }
        return a.bytes.withUnsafeBufferPointer { left in
            b.bytes.withUnsafeBufferPointer { right in
                lq_correlation(left.baseAddress, right.baseAddress, left.count, a.width, a.height,
                               focal, angle, shiftY, strideBy)
            }
        }
    }
}
