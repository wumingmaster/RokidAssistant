import Foundation
import CryptoKit

// One ephemeral ECDH exchange per foreground transfer. Never broadcast a sample.
struct HRVKey {
    let publicBytes: Data
    let code: String
    private let key: SymmetricKey

    init(phone: Data) throws {
        let local = P256.KeyAgreement.PrivateKey()
        let remote = try P256.KeyAgreement.PublicKey(derRepresentation: phone)
        let secret = try local.sharedSecretFromKeyAgreement(with:remote)
        publicBytes = local.publicKey.derRepresentation
        let transcript = phone + publicBytes
        let bytes = secret.hkdfDerivedSymmetricKey(using: SHA256.self,
            salt: Data("Leqi-HRV-1".utf8), sharedInfo: transcript, outputByteCount: 36)
            .withUnsafeBytes { Data($0) }
        key = SymmetricKey(data:bytes.prefix(32))
        let n = bytes.suffix(4).reduce(UInt32(0)) { ($0 << 8) | UInt32($1) }
        code = String(format:"%06u",n % 1000000)
    }
    static func mac(_ key:SymmetricKey,_ tag:UInt8,_ data:Data)->Data {
        Data(HMAC<SHA256>.authenticationCode(for:Data([tag])+data,using:key))
    }
    var pairing:Data { Self.mac(key,0,Data("Leqi-HRV-pair-v1".utf8)) }
    static func automatic(secret:Data,challenge:Data,sample:String)throws->Data {
        guard challenge.count==48, secret.count==32 else {throw CryptoKitError.incorrectParameterSize}
        let nonce=challenge.prefix(16)
        let secretKey=SymmetricKey(data:secret)
        guard HMAC<SHA256>.isValidAuthenticationCode(challenge.suffix(32),
                authenticating:Data([1])+nonce,using:secretKey) else {throw CryptoKitError.authenticationFailure}
        let session=SymmetricKey(data:mac(secretKey,2,nonce))
        guard let data=try AES.GCM.seal(Data(sample.utf8),using:session).combined else {
            throw CryptoKitError.incorrectParameterSize
        }
        return data
    }
    func seal(_ sample: String) throws -> Data {
        guard let data = try AES.GCM.seal(Data(sample.utf8),using:key).combined else {
            throw CryptoKitError.incorrectParameterSize
        }
        return data
    }
}

import CoreBluetooth
import Combine
import Security
import WatchKit

enum WatchPair {
    static var query:[String:Any] {
        [kSecClass as String:kSecClassGenericPassword,kSecAttrService as String:"party.xiaoyu.leqi.hrv.pair",
         kSecAttrAccount as String:"xiaomi"]
    }
    static func save(_ secret:Data,_ peer:UUID)->Bool {
        var args=query
        args[kSecValueData as String]=secret
        args[kSecAttrAccessible as String]=kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        SecItemDelete(query as CFDictionary)
        guard SecItemAdd(args as CFDictionary,nil)==errSecSuccess else {return false}
        UserDefaults.standard.set(peer.uuidString,forKey:"peer")
        return true
    }
    static func read()->Data? {
        var args=query
        args[kSecReturnData as String]=true
        var result:CFTypeRef?
        guard SecItemCopyMatching(args as CFDictionary,&result)==errSecSuccess else {return nil}
        return result as? Data
    }
    static func forget(){
        SecItemDelete(query as CFDictionary)
        UserDefaults.standard.removeObject(forKey:"peer")
    }
}

final class DirectHRV: NSObject, ObservableObject, CBCentralManagerDelegate, CBPeripheralDelegate {
    @Published var status = "" {
        didSet {
            // Diagnostic state only. Never record a passcode, sample or device identifier.
            if !status.isEmpty {UserDefaults.standard.set(status,forKey:"lastStage")}
        }
    }
    @Published private(set) var code: String?
    @Published private(set) var running = false
    private let service = CBUUID(string:"8A39CD61-15AB-4DED-AF55-83E75E32BC01")
    private let readID = CBUUID(string:"8A39CD61-15AB-4DED-AF55-83E75E32BC02")
    private let writeID = CBUUID(string:"8A39CD61-15AB-4DED-AF55-83E75E32BC03")
    private var central: CBCentralManager?
    private var peer: CBPeripheral?
    private var output: CBCharacteristic?
    private var key: HRVKey?
    private var packets = [Data]()
    private var sending = false
    private var timeout: Timer?
    private var retryTimer:Timer?
    private var attempt=0
    private var deadline=Date.distantPast
    private var skip=Set<UUID>()
    private var scan=false

    func recoverStalled(){
        if running && automaticSample != nil && Date() >= deadline {
            finish("上次连接已超时，将重试")
        }
    }
    private func resetTransport(){
        retryTimer?.invalidate()
        retryTimer=nil
        central?.delegate=nil
        peer?.delegate=nil
        if central?.state == .poweredOn {
            central?.stopScan()
            if let peer {central?.cancelPeripheralConnection(peer)}
        }
        central=nil
        peer=nil
        output=nil
        sending=false
        packets.removeAll()
    }
    private func armRetry(){
        retryTimer?.invalidate()
        guard automaticSample != nil,attempt<2 else{return}
        retryTimer=Timer.scheduledTimer(withTimeInterval:4,repeats:false){[weak self] _ in
            self?.retry("小米未应答")
        }
    }
    private func retry(_ reason:String,untrusted:Bool=false){
        guard running else{return}
        guard automaticSample != nil,attempt<2,deadline.timeIntervalSinceNow>1.5 else {
            finish(reason+"，下次自动补传");return
        }
        if untrusted,let peer {skip.insert(peer.identifier)}
        attempt+=1
        resetTransport()
        scan=WKApplication.shared().applicationState != .background
        status="正在重连小米 · \(attempt)/2"
        retryTimer=Timer.scheduledTimer(withTimeInterval:attempt==1 ? 0.4:1.2,repeats:false){[weak self] _ in
            guard let self,self.running else{return}
            self.central=CBCentralManager(delegate:self,queue:.main)
            self.armRetry()
        }
    }

    private var automaticSample:String?
    private var secret:Data?
    private var done:((Bool)->Void)?
    var onPair:(()->Void)?
    func start(sample:String?=nil,completion:((Bool)->Void)?=nil) {
        guard !running else { completion?(false); return }
        done=completion
        automaticSample=sample
        if sample != nil {
            guard let saved=WatchPair.read() else { finish("无法读取配对，请解锁手表。");return }
            secret=saved
        }
        skip.removeAll()
        scan=false
        attempt=0
        running = true
        status = "正在准备蓝牙…"
        central = CBCentralManager(delegate:self,queue:.main)
        let duration:Double=sample==nil ? 80 : (WKApplication.shared().applicationState == .background ? 10 : 17)
        deadline=Date().addingTimeInterval(duration)
        armRetry()
        timeout = Timer.scheduledTimer(withTimeInterval:duration,repeats:false) { [weak self] _ in
            self?.finish("连接超时，请在小米重新开启接收。")
        }
    }
    func finish(_ text:String,success:Bool=false) {
        timeout?.invalidate()
        running = false
        resetTransport()
        key = nil
        code = nil
        sending = false
        packets.removeAll()
        automaticSample=nil
        secret=nil
        status = text
        let completion=done
        done=nil
        completion?(success)
    }
    func centralManagerDidUpdateState(_ manager:CBCentralManager) {
        guard central === manager else { return }
        switch manager.state {
        case .poweredOn:
            status = "正在查找附近的小米…"
            if !scan,automaticSample != nil,
               let id=UUID(uuidString:UserDefaults.standard.string(forKey:"peer") ?? ""),
               let p=manager.retrievePeripherals(withIdentifiers:[id]).first,!skip.contains(p.identifier) {
                status="正在连接已配对的小米…"
                peer=p
                p.delegate=self
                manager.connect(p)
            } else if WKApplication.shared().applicationState != .background {
                manager.scanForPeripherals(withServices:[service])
            } else { finish("请前台重新连接一次。") }
        case .unknown,.resetting: break
        case .unauthorized: finish("请允许乐奇 HRV 使用蓝牙。")
        default: finish("蓝牙不可用，请检查手表设置。")
        }
    }
    func centralManager(_ manager:CBCentralManager,didDiscover p:CBPeripheral,
                        advertisementData:[String:Any],rssi RSSI:NSNumber) {
        guard manager === central, peer == nil,!skip.contains(p.identifier) else { return }
        peer = p
        manager.stopScan()
        p.delegate = self
        status = "正在连接小米…"
        manager.connect(p)
    }
    func centralManager(_ manager:CBCentralManager,didFailToConnect p:CBPeripheral,error:Error?) {
        if manager === central && p === peer { retry("未能连接小米") }
    }
    func centralManager(_ manager:CBCentralManager,didDisconnectPeripheral p:CBPeripheral,error:Error?) {
        if manager === central && p === peer { retry("蓝牙连接中断") }
    }
    func centralManager(_ manager:CBCentralManager,didConnect p:CBPeripheral) {
        if manager === central && peer === p { status="正在查找接收服务…";armRetry();p.discoverServices([service]) }
    }
    func peripheral(_ p:CBPeripheral,didDiscoverServices error:Error?) {
        guard p === peer else { return }
        guard error == nil, let match = p.services?.first(where:{$0.uuid == service}) else {
            retry("未发现接收服务"); return
        }
        p.discoverCharacteristics([readID,writeID],for:match)
    }
    func peripheral(_ p:CBPeripheral,didDiscoverCharacteristicsFor s:CBService,error:Error?) {
        guard p === peer else { return }
        guard error == nil, let input = s.characteristics?.first(where:{$0.uuid == readID}),
              let out = s.characteristics?.first(where:{$0.uuid == writeID}) else {
            retry("接收服务不兼容"); return
        }
        output = out
        status = "正在建立加密连接…"
        p.readValue(for:input)
    }
    func peripheral(_ p:CBPeripheral,didUpdateValueFor c:CBCharacteristic,error:Error?) {
        guard p === peer, c.uuid == readID else { return }
        if let sample=automaticSample,let saved=secret {
            guard error==nil, let challenge=c.value,
                  let box=try? HRVKey.automatic(secret:saved,challenge:challenge,sample:sample) else {
                retry("未能验证接收端",untrusted:error==nil);return
            }
            armRetry()
            sending=true
            write(box,kind:2)
            return
        }
        guard error == nil, let der = c.value, let session = try? HRVKey(phone:der) else {
            finish("无法验证小米密钥，请重试。"); return
        }
        key = session
        write(session.publicBytes,kind:1)
    }
    func send(_ sample:String) {
        guard running,code != nil,!sending else {return}
        guard let bytes=try? key?.seal(sample) else {finish("加密失败，请重新连接");return}
        timeout?.invalidate()
        timeout=Timer.scheduledTimer(withTimeInterval:10,repeats:false){[weak self] _ in
            self?.finish("小米未应答，请重新连接")
        }
        code = nil
        sending = true
        status = "正在发送 HRV…"
        write(bytes,kind:2)
    }
    private func write(_ bytes:Data,kind:UInt8) {
        for offset in stride(from:0,to:bytes.count,by:18) {
            let end = min(offset+18,bytes.count)
            packets.append(Data([kind | (end == bytes.count ? 0x80 : 0),UInt8(offset/18)]) + bytes[offset..<end])
        }
        next()
    }
    private func next() {
        guard let peer, let output, !packets.isEmpty else { finish("蓝牙通道不可用"); return }
        if sending {status="正在发送 · 剩余 \(packets.count) 包"}
        peer.writeValue(packets.removeFirst(),for:output,type:.withResponse)
    }
    func peripheral(_ p:CBPeripheral,didWriteValueFor c:CBCharacteristic,error:Error?) {
        guard p === peer, c === output else { return }
        guard error == nil else { retry("小米未确认接收"); return }
        if !packets.isEmpty { next() }
        else if sending {
            if automaticSample != nil {
                UserDefaults.standard.set(p.identifier.uuidString,forKey:"peer")
                finish("小米已确认接收",success:true)
            } else if let key,WatchPair.save(key.pairing,p.identifier) {
                finish("请在小米确认配对",success:true)
                onPair?()
            } else { finish("无法保存配对，请重试。") }
        }
        else { status = "核对小米上的数字"; code = key?.code }
    }
}
