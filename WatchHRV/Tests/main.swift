import Foundation
let k = try HRVKey(phone:Data(base64Encoded:CommandLine.arguments[1])!)
print(k.publicBytes.base64EncodedString())
print(k.code)
print(try k.seal("LEQI1:SDNN:1700000000:1200").base64EncodedString())
fflush(stdout)
let c=Data(base64Encoded:readLine()!)!
let box=try HRVKey.automatic(secret:k.pairing,challenge:c,sample:"RbLEQI1:SDNN:1700000000:1200")
guard (try? HRVKey.automatic(secret:Data(repeating:0,count:32),challenge:c,sample:"invalid"))==nil else{fatalError()}
print(box.base64EncodedString())
