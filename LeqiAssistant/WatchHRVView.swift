import SwiftUI
import HealthKit
import CoreImage.CIFilterBuiltins

struct WatchHRVView: View {
    @Environment(\.scenePhase) private var phase
    @State private var message = "读取过去 7 天最新一条非手填的 Apple 健康 HRV。"
    @State private var busy = false
    @State private var image: UIImage?
    @State private var revision = UUID()
    private let store = HKHealthStore()
    var body: some View {
        Form {
            Section("心率变异性 · SDNN") {
                Text(message)
                if let image, phase == .active {
                    Image(uiImage: image).interpolation(.none).resizable().scaledToFit()
                        .padding().background(Color.white).accessibilityLabel("离线 HRV 二维码")
                    Button("隐藏读数和二维码") { clear() }
                }
                Button(busy ? "正在读取…" : "读取最新 HRV") { Task { await read() } }.disabled(busy)
            }
            Section("离线传输") {
                Text("打开小米上的乐奇助手，进入「日常 → 运动健康」，点「扫描 iPhone HRV」对准此码。二维码只含 SDNN 数值和采样时间，请勿转发。")
                Text("请先让 Apple Watch 同步到这台 iPhone。这里不修改健康记录，也不将 SDNN 换算成压力分数。")
            }
        }.navigationTitle("Apple 健康").onDisappear { clear() }
         .onChange(of: phase) { _, state in if state == .background { clear() } }
         .privacySensitive()
    }
    private func clear() {
        revision = UUID(); image = nil; message = "轻点读取最新 HRV。"
    }
    @MainActor private func read() async {
        guard HKHealthStore.isHealthDataAvailable() else { message = "设备不支持 Apple 健康。"; return }
        busy = true
        defer { busy = false }
        clear()
        let id = revision
        let type = HKQuantityType(.heartRateVariabilitySDNN)
        do {
            try await store.requestAuthorization(toShare: [], read: [type])
            let period = HKQuery.predicateForSamples(withStart: Date().addingTimeInterval(-604800), end: Date(), options: [.strictStartDate, .strictEndDate])
            let query = HKSampleQueryDescriptor(predicates: [.quantitySample(type: type, predicate: period)], sortDescriptors: [SortDescriptor(\.endDate, order: .reverse)])
            let samples = try await query.result(for: store)
            guard revision == id else { return }
            guard let sample = samples.first(where: { ($0.metadata?[HKMetadataKeyWasUserEntered] as? Bool) != true }) else {
                message = "未读到近 7 天的 HRV。请在健康 App 检查心率变异性记录和乐奇助手的读取权限。"; return
            }
            let ms = sample.quantity.doubleValue(for: .secondUnit(with: .milli))
            let timestamp = Int64(sample.endDate.timeIntervalSince1970)
            guard let value = Int32(exactly: (ms * 100).rounded()),
                  lq_hrv(Int64(Date().timeIntervalSince1970), timestamp, value) else {
                message = "这条 HRV 记录无法导入，请刷新后重试。"
                return
            }
            let text = "LEQI1:SDNN:\(timestamp):\(value)"
            let code = CIFilter.qrCodeGenerator()
            code.message = Data(text.utf8)
            code.correctionLevel = "M"
            guard let qr = code.outputImage?.transformed(by: CGAffineTransform(scaleX: 12, y: 12)),
                  let cg = CIContext().createCGImage(qr, from: qr.extent) else { message = "生成失败，请重试。"; return }
            message = String(format: "%.1f ms", ms) + "  ·  " + sample.endDate.formatted(date: .abbreviated, time: .shortened) + "\n来源  " + sample.sourceRevision.source.name
            image = UIImage(cgImage: cg)
        } catch { if revision == id { message = "健康读取失败，请检查系统权限。" } }
    }
}
