import Foundation

nonisolated struct PracticeFeedbackGuard {
    private var sustainedTime: TimeInterval = 0

    mutating func observe(rms: Float, peak: Float, duration: TimeInterval) -> Bool {
        sustainedTime = lq_feedback(sustainedTime, rms, peak, duration, true)
        return sustainedTime >= 0.65
    }
}
