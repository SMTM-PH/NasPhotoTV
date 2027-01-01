// macOS 回环测试，不连接 NAS。仓库根目录执行
// swiftc apple/NasPhotoTV/Core/{Json,FnOsCrypto}.swift apple/NasPhotoTV/Data/{FnOsPhotoTransfer,MusicStore}.swift apple/Tests/PhonePhotoTransferTests.swift -o /tmp/photo-test && /tmp/photo-test
import Foundation
import JavaScriptCore

@main
struct PhonePhotoTransferTests {
    static func receipts() throws {
        let name = "NASPhotoTV_test.jpg"
        func check(_ response: [String: Any]) throws {
            try PhotoImportReceipt.validate(Json(response), originalName: name)
        }
        let row = ["error": 0]
        try check(["code": 0, "data": ["list": [row]]])
        try check(["errno": "0", "data": [["error": NSNull()]]])
        try check(["code": 0, "data": [["original_name": name]]])
        try check(["code": 0, "data": [["original_name": name, "error": false]]])
        try check(["code": 0, "data": [["error": "  "]]])
        let incomplete: [[String: Any]] = [
            [:], ["data": [row]], ["code": false, "data": [row]],
            ["code": 0.1, "data": [row]], ["code": 0, "data": ["list": []]],
            ["code": 0, "data": [[:]]], ["code": 0, "data": [row, row]],
            ["code": 0, "data": [["status": "failed"]]],
            ["code": 0, "data": [["original_name": "other.jpg", "error": 0]]],
            ["code": 0, "data": [["original_name": NSNull(), "error": true]]],
            ["code": 0, "data": [["error": "0"]]],
            ["code": 0, "data": [["original_name": name, "error": " FALSE "]]],
            ["code": 0, "data": [["error": ["code": 0]]]],
            ["code": 0, "data": [["error": [0]]]]
        ]
        for response in incomplete {
            do {
                try check(response)
                fatalError("不完整的回执被误判为成功")
            } catch is FnOsPhotoImportUncertain {}
        }
        let refused: [[String: Any]] = [
            ["code": 403], ["code": 0, "data": [["error": "no access"]]],
            ["code": 0, "data": [["original_name": name, "error": true]]],
            ["code": 0, "data": [["error": 1]]]
        ]
        for response in refused {
            do {
                try check(response)
                fatalError("明确拒绝被误判为成功")
            } catch is FnOsError {}
        }
    }

    // 运行接收页原有脚本，以合成的文件和响应模拟批次传输。
    static func queue(_ page: String) {
        let context = JSContext()!
        context.exceptionHandler = { _, error in fatalError(error!.toString()) }
        let script = page.components(separatedBy: "<script>")[1].components(separatedBy: "</script>")[0]
        context.evaluateScript("""
            const dom={'#photo':{},'#send':{},'#imported':{hidden:true},'#status':{}};
            const document={querySelector:key=>dom[key]};
            let seed=0, approved=false, done=false;
            const crypto={getRandomValues:a=>a.fill(++seed)};
            const confirm=()=>approved;
            const calls=[], responses=[200,0,409,200,409,200];
            async function fetch(_,request){
              const id=request.headers['X-Upload-Id'];
              calls.push([request.body.name,id]);
              const code=responses.shift();
              if(!code)throw Error('offline');
              return {status:code,text:async()=>''};
            }
            \(script)
            function check(condition){if(!condition)throw Error(JSON.stringify(calls))}
            (async()=>{
              picker.files=[{name:'a'},{name:'b'},{name:'c'}];
              await button.onclick();
              check(calls.length===2 && imported.hidden);
              let prevented=false;
              picker.onclick({preventDefault:()=>{prevented=true}});
              check(prevented);
              await button.onclick();
              check(!imported.hidden && calls[1][1]===calls[2][1]);
              await button.onclick();
              check(calls.length===3);
              await imported.onclick();
              check(calls.map(c=>c[0]).join('')==='abbc');
              picker.files=[{name:'d'}];picker.onchange();
              await button.onclick();approved=true;await button.onclick();
              check(calls.length===6 && calls[4][1]!==calls[5][1]);
              done=true;
            })().catch(e=>{done=String(e)});
            """)
        precondition(context.evaluateScript("done === true")!.toBool(), context.evaluateScript("String(done)")!.toString())
    }

    @MainActor
    static func main() async throws {
        try receipts()
        var writes = 0
        var refusedOnce = false
        let server = LocalUploadServer { data in
            writes += 1
            if data.first == 3, !refusedOnce {
                refusedOnce = true
                return (502, "保存失败")
            }
            return data.first == 2 ? (409, "待核对") : (200, "已入库")
        }
        precondition(server.start(loopbackOnly: true))
        defer { server.stop() }
        let first = URL(string: server.urls[0])!
        let (page, _) = try await URLSession.shared.data(from: first)
        queue(String(decoding: page, as: UTF8.self))
        func post(_ page: URL, _ id: String, _ byte: UInt8, expected: Int) async throws {
            var request = URLRequest(url: page.appending(path: "upload"), timeoutInterval: 3)
            request.httpMethod = "POST"
            request.httpBody = Data([byte])
            request.setValue(id, forHTTPHeaderField: "X-Upload-Id")
            let (_, response) = try await URLSession.shared.data(for: request)
            precondition((response as? HTTPURLResponse)?.statusCode == expected)
        }
        let a = String(repeating: "a", count: 32)
        let b = String(repeating: "b", count: 32)
        let c = String(repeating: "c", count: 32)
        try await post(first, "bad", 1, expected: 400)
        try await post(first, a, 1, expected: 200)
        try await post(first, a, 1, expected: 200)
        try await post(first, a, 2, expected: 400)
        try await post(first, b, 2, expected: 409)
        try await post(first, b, 2, expected: 409)
        precondition(writes == 2)
        try await post(first, c, 3, expected: 502)
        try await post(first, c, 3, expected: 200)
        precondition(writes == 4)
        server.stop()
        precondition(server.start(loopbackOnly: true))
        let second = URL(string: server.urls[0])!
        var old = URLComponents(url: first, resolvingAgainstBaseURL: false)!
        old.port = second.port
        try await post(old.url!, a, 1, expected: 404)
        try await post(second, a, 2, expected: 409)
        precondition(writes == 5)
        print("P0-14 入库回执、批次中断、手动核对、重复请求与旧链接隔离通过")
    }
}
