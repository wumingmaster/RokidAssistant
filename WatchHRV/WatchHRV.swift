import SwiftUI
import HealthKit
import WatchKit

@main struct WatchHRVApp: App {
    @WKApplicationDelegateAdaptor(SyncDelegate.self) var delegate
    var body:some Scene { WindowGroup { HRVScreen() } }
}

final class SyncDelegate:NSObject,WKApplicationDelegate {
    func applicationDidFinishLaunching(){ Sync.shared.restore() }
    func applicationDidBecomeActive(){ Sync.shared.activate() }
    func applicationDidEnterBackground(){ Sync.shared.enteredBackground() }
    func handle(_ tasks:Set<WKRefreshBackgroundTask>){
        for task in tasks {
            guard let refresh=task as? WKApplicationRefreshBackgroundTask else {
                task.setTaskCompletedWithSnapshot(false)
                continue
            }
            Sync.shared.refresh(refresh)
        }
    }
}

@MainActor final class Sync:ObservableObject {
    static let shared=Sync()
    let link=DirectHRV()
    private let store=HKHealthStore()
    private let type=HKQuantityType(.heartRateVariabilitySDNN)
    private var observer:HKObserverQuery?
    private let defaults=UserDefaults.standard
    @Published var paired=UserDefaults.standard.string(forKey:"peer") != nil
    @Published var busy=false
    @Published var trial=false
    @Published var note=""
    @Published var lastSuccess=UserDefaults.standard.object(forKey:"confirmedAt") as? Date
    private var lastActive=Date.distantPast
    private var retry:Task<Void,Never>?
    private var remainingRetries=0

    func activate(){
        guard paired,!trial else{return}
        link.recoverStalled()
        guard !busy,!link.running,Date().timeIntervalSince(lastActive)>15 else{return}
        lastActive=Date()
        remainingRetries=2
        begin("A")
    }
    private func confirmed(_ ok:Bool){
        retry?.cancel()
        if ok {
            let now=Date()
            lastSuccess=now
            defaults.set(now,forKey:"confirmedAt")
            defaults.removeObject(forKey:"retry")
        } else if paired {
            defaults.set(true,forKey:"retry")
            guard remainingRetries>0,WKApplication.shared().applicationState == .active else{return}
            let seconds:UInt64=remainingRetries==2 ? 6:20
            remainingRetries-=1
            retry=Task { [weak self] in
                try? await Task.sleep(nanoseconds:seconds*1_000_000_000)
                guard !Task.isCancelled,let self,self.paired,!self.trial,
                    WKApplication.shared().applicationState == .active else{return}
                self.begin("A")
            }
        }
    }
    private var generation=0
    private var sample:String?
    private var lastObserver=Date.distantPast
    private var work:Task<Void,Never>?

    func restore(){
        link.onPair={ [weak self] in
            guard let self else {return}
            self.paired=true
            self.observe()
            self.schedule(trial:false)
        }
        if paired {
            observe()
            // An update or a missed wake may leave a past date in preferences.
            if (defaults.object(forKey:"nextRefresh") as? Date ?? .distantPast) < Date()
                || defaults.string(forKey:"refreshBuild") != Bundle.main.object(forInfoDictionaryKey:"CFBundleVersion") as? String {
                schedule(trial:false)
            }
        }
    }
    private func observe(){
        guard observer==nil,HKHealthStore.isHealthDataAvailable() else {return}
        let query=HKObserverQuery(sampleType:type,predicate:nil){ [weak self] _,complete,error in
            Task { @MainActor in
                guard let self,self.paired,error==nil,
                      Date().timeIntervalSince(self.lastObserver)>30 else {complete();return}
                self.link.recoverStalled()
                if self.busy || self.link.running {complete();return}
                self.lastObserver=Date()
                self.begin("H",completion:{complete()})
            }
        }
        observer=query
        store.execute(query)
        store.enableBackgroundDelivery(for:type,frequency:.hourly){[weak self] ok,_ in
            if !ok {Task { @MainActor in self?.note="新样本通知未启用，保留定时补查。" }}
        }
    }
    func forget(){
        generation+=1
        work?.cancel()
        retry?.cancel()
        lastSuccess=nil
        for key in ["confirmedAt","nextRefresh","retry"] {defaults.removeObject(forKey:key)}
        if link.running{link.finish("已断开")}
        if let observer{store.stop(observer)}
        observer=nil
        store.disableBackgroundDelivery(for:type){_,_ in}
        WatchPair.forget()
        paired=false
        trial=false
        defaults.removeObject(forKey:"trialUntil")
        busy=false
        sample=nil
        link.status="请同时在小米解除配对。"
        note=""
    }
    func startTrial(){
        guard paired else{return}
        retry?.cancel()
        trial=true
        link.status="请按表冠返回表盘"
        note="退到后台时试发一次，再申请 1 分钟后唤醒。"
    }
    func enteredBackground(){
        if !paired {sample=nil;if link.running{link.finish("配对请保持前台")};return}
        if trial {
            trial=false
            defaults.set(Date().addingTimeInterval(600),forKey:"trialUntil")
            schedule(trial:true)
            begin("T")
        }
    }
    private func schedule(trial:Bool){
        guard paired else{return}
        let target=Date().addingTimeInterval(trial ? 60:3600)
        WKApplication.shared().scheduleBackgroundRefresh(withPreferredDate:target,
            userInfo:nil){[weak self] error in
            Task { @MainActor in
                guard self?.paired==true else{return}
                if error==nil {
                    self?.defaults.set(target,forKey:"nextRefresh")
                    self?.defaults.set(Bundle.main.object(forInfoDictionaryKey:"CFBundleVersion"),forKey:"refreshBuild")
                }
                if error != nil {self?.defaults.removeObject(forKey:"nextRefresh");self?.note="后台刷新申请失败"}
                else if trial {self?.note="已申请后台测试，实际时间由系统决定。"}
            }
        }
    }
    func refresh(_ task:WKApplicationRefreshBackgroundTask){
        guard paired else {task.setTaskCompletedWithSnapshot(false);return}
        link.recoverStalled()
        schedule(trial:false)
        let test=(defaults.object(forKey:"trialUntil") as? Date ?? .distantPast)>Date()
        defaults.removeObject(forKey:"trialUntil")
        var ended=false
        let end={
            if !ended {ended=true;task.setTaskCompletedWithSnapshot(false)}
        }
        task.expirationHandler={ Task { @MainActor in end() } }
        begin(test ? "R":"F",completion:end)
    }
    func confirm(){
        guard let sample else {link.finish("读取已中断，请重新连接");return}
        link.send(sample)
    }
    func begin(_ trigger:String,completion:@escaping ()->Void={}){
        guard !busy,!link.running,paired || trigger=="M" else {completion();return}
        retry?.cancel()
        busy=true
        let g=generation
        let background=WKApplication.shared().applicationState == .background
        let mode=trigger+(background ? "b":"f")
        link.status="正在读取最新 HRV…"
        work=Task {
            var handedOff=false
            defer {
                if g==generation {busy=false}
                if !handedOff {completion()}
            }
            do{
                guard HKHealthStore.isHealthDataAvailable() else {link.status="健康数据不可用";return}
                if trigger=="M" && !paired {try await store.requestAuthorization(toShare:[],read:[type])}
                let period=HKQuery.predicateForSamples(withStart:Date().addingTimeInterval(-604800),end:Date(),options:[.strictStartDate,.strictEndDate])
                let request=HKSampleQueryDescriptor(predicates:[.quantitySample(type:type,predicate:period)],sortDescriptors:[SortDescriptor(\.endDate,order:.reverse)])
                let samples=try await request.result(for:store)
                guard g==generation,!Task.isCancelled else{return}
                guard let latest=samples.first(where:{($0.metadata?[HKMetadataKeyWasUserEntered] as? Bool) != true}) else {
                    link.status="未读到样本，请检查健康权限。";return
                }
                let ms=latest.quantity.doubleValue(for:.secondUnit(with:.milli))
                guard ms.isFinite,ms>0,ms<10000 else {link.status="读数无效";return}
                let raw="LEQI1:SDNN:\(Int(latest.endDate.timeIntervalSince1970)):\(Int((ms*100).rounded()))"
                if !paired {
                    guard WKApplication.shared().applicationState != .background else{return}
                    sample=raw
                    link.start()
                } else {
                    sample=nil
                    handedOff=true
                    link.start(sample:mode+raw){ success in
                        if self.generation==g {self.confirmed(success)}
                        if background {
                            let origin=trigger=="T" ? "退后台":trigger=="H" ? "新样本检查":"系统刷新"
                            self.note=origin+(success ? "已送达 ":"未送达 ")+Date().formatted(date:.omitted,time:.standard)
                        }
                        completion()
                    }
                }
            }catch{link.status="读取失败，请解锁手表并检查权限。"}
        }
    }
}

struct HRVScreen:View {
    @ObservedObject var sync=Sync.shared
    @ObservedObject var link=Sync.shared.link
    @Environment(\.scenePhase) private var phase
    @State private var confirmForget=false
    var body:some View {
        ScrollView {
            if !link.running { Text(sync.paired ? "已记住小米":"手表直连 0.3.3").bold().foregroundStyle(.mint) }
            Text(link.status.isEmpty ? (sync.paired ? "自动同步已启用":"请先在小米开启蓝牙接收"):link.status).font(.footnote)
            if link.running {
                if let code=link.code {
                    Text(code).font(.title2.monospacedDigit()).bold().privacySensitive()
                    Button("一致，配对"){sync.confirm()}.tint(.cyan)
                }
                if link.code==nil {ProgressView().controlSize(.small)}
                Button("取消"){link.finish("已取消")}.font(.caption)
            } else if !sync.busy {
                Button(sync.paired ? "立即同步":"连接小米"){sync.begin("M")}.tint(.green)
                if sync.paired {
                    if let at=sync.lastSuccess {
                        Text("最近确认 "+at.formatted(date:.omitted,time:.standard)).font(.caption2)
                    }
                    Button("后台测试"){sync.startTrial()}
                    Text(sync.note.isEmpty ? "打开时自动同步，后台按系统调度补查。":sync.note).font(.caption2)
                    Button("忘记小米",role:.destructive){confirmForget=true}
                }
            }
        }.onAppear {if phase == .active {sync.activate()}}
        .onChange(of:phase){_,next in
            if next == .active {sync.activate()}
            if next == .background && sync.trial {sync.enteredBackground()}
        }.alert("解除配对并停止同步？",isPresented:$confirmForget){
            Button("解除",role:.destructive){sync.forget()}
            Button("取消",role:.cancel){}
        }
    }
}
