import Foundation
import AVFAudio
import Security
import Darwin

// MARK: - 曲目存储（对标 Android SlideshowMusic）

final class MusicStore: ObservableObject {

    static let shared = MusicStore()

    @Published private(set) var trackNames: [String] = []
    /// 同名文件替换后列表内容可能不变，仍需让正在试听的「最新上传」重新读取。
    @Published private(set) var revision: Int = 0

    let dir: URL = {
        let base = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        let target = base.appendingPathComponent("slideshow_music", isDirectory: true)
        try? FileManager.default.createDirectory(at: target, withIntermediateDirectories: true)
        return target
    }()

    private init() { refresh() }

    var latestName: String? { trackNames.first }

    var latestURL: URL? {
        guard let name = latestName else { return nil }
        return dir.appendingPathComponent(name)
    }

    func refresh() {
        let fm = FileManager.default
        let files = (try? fm.contentsOfDirectory(at: dir, includingPropertiesForKeys: [.contentModificationDateKey])) ?? []
        trackNames = files
            .filter { url in
                guard url.pathExtension != "uploading" else { return false }
                guard let values = try? url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey]) else { return false }
                return (values.isRegularFile ?? false) && (values.fileSize ?? 0) > 0
            }
            .sorted {
                let a = (try? $0.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate ?? .distantPast
                let b = (try? $1.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate ?? .distantPast
                return a > b
            }
            .map { $0.lastPathComponent }
        revision += 1
    }

    static func sanitizeName(_ raw: String) -> String {
        var name = raw
            .split(separator: "/").last.map(String.init) ?? raw
        name = name.split(separator: "\\").last.map(String.init) ?? name
        let invalid = CharacterSet(charactersIn: "\\/:*?\"<>|").union(.controlCharacters)
        name = String(name.unicodeScalars.map { invalid.contains($0) ? "_" : Character($0) })
        return String(name.trimmingCharacters(in: .whitespaces).prefix(120))
    }
}

// MARK: - 上传服务（对标 Android MusicUploadServer：8899 起 10 个端口，token 路径鉴权）

final class LocalUploadServer: ObservableObject {

    // 关闭面板时一并断开已接收、仍在传输正文的连接。重新打开后只接受新链接。
    private let clientLock = NSLock()
    private var activeToken: String?
    private var clients = Set<Int32>()
    private let photoHandler: (@MainActor (Data) async -> (Int, String))?
    private let photoSlot = DispatchSemaphore(value: 1)
    private var photoReceipts: [String: (digest: String, status: Int, message: String)] = [:]
    private var listenFd: Int32 = -1
    private var worker: Thread?
    @Published private(set) var urls: [String] = []

    init(photoHandler: (@MainActor (Data) async -> (Int, String))? = nil) {
        self.photoHandler = photoHandler
    }

    func start(loopbackOnly: Bool = false) -> Bool {
        guard listenFd < 0 else { return true }
        let ports = photoHandler == nil ? 8899..<8909 : 8910..<8920
        for port in ports {
            let fd = socket(AF_INET, SOCK_STREAM, 0)
            guard fd >= 0 else { continue }
            var reuse: Int32 = 1
            setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &reuse, socklen_t(MemoryLayout<Int32>.size))
            var addr = sockaddr_in()
            addr.sin_family = sa_family_t(AF_INET)
            addr.sin_port = UInt16(port).bigEndian
            addr.sin_addr.s_addr = loopbackOnly ? inet_addr("127.0.0.1") : UInt32(0).bigEndian
            let bound = withUnsafePointer(to: &addr) { ptr in
                ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sa in
                    bind(fd, sa, socklen_t(MemoryLayout<sockaddr_in>.size))
                }
            }
            if bound == 0, listen(fd, 50) == 0 {
                listenFd = fd
                let token = UUID().uuidString.lowercased()
                clientLock.withLock { activeToken = token }
                let addresses = loopbackOnly ? ["127.0.0.1"] : Self.lanAddresses()
                urls = addresses.map { "http://\($0):\(port)/u/\(token)/" }
                let capturedFd = fd
                worker = Thread { self.acceptLoop(fd: capturedFd, token: token) }
                worker?.name = "local-upload"
                worker?.start()
                return true
            }
            close(fd)
        }
        return false
    }

    func stop() {
        clientLock.withLock {
            activeToken = nil
            photoReceipts.removeAll()
            for client in clients { shutdown(client, SHUT_RDWR) }
        }
        if listenFd >= 0 {
            let fd = listenFd
            listenFd = -1
            shutdown(fd, SHUT_RDWR)
            close(fd)
        }
        urls = []
        worker = nil
    }

    private func acceptLoop(fd: Int32, token: String) {
        while clientLock.withLock({ activeToken == token }) {
            let client = accept(fd, nil, nil)
            if client < 0 { break }
            let accepted = clientLock.withLock {
                activeToken == token && clients.insert(client).inserted
            }
            guard accepted else { close(client); break }
            DispatchQueue.global(qos: .userInitiated).async { [self] in
                handle(client: client, token: token)
                _ = clientLock.withLock { clients.remove(client) }
                close(client)
            }
        }
    }

    private func handle(client: Int32, token: String) {
        var timeout = timeval(tv_sec: 15, tv_usec: 0)
        setsockopt(client, SOL_SOCKET, SO_RCVTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size))
        setsockopt(client, SOL_SOCKET, SO_SNDTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size))
        var noPipe: Int32 = 1
        setsockopt(client, SOL_SOCKET, SO_NOSIGPIPE, &noPipe, socklen_t(MemoryLayout<Int32>.size))
        var buffer = [UInt8]()
        var chunk = [UInt8](repeating: 0, count: 4096)
        var headerEnd: Int?
        while buffer.count < 8192 {
            let n = chunk.withUnsafeMutableBytes { recv(client, $0.baseAddress, 4096, 0) }
            if n <= 0 { break }
            buffer.append(contentsOf: chunk[0..<n])
            if let end = Self.headerEnd(in: buffer) {
                headerEnd = end
                break
            }
        }
        guard let end = headerEnd else { return }
        let headerData = Data(buffer[0..<end])
        guard let header = String(data: headerData, encoding: .utf8) else { return }
        let lines = header.split(separator: "\r\n").map(String.init)
        guard let first = lines.first else { return }
        let parts = first.split(separator: " ").map(String.init)
        guard parts.count >= 2 else { return }
        let method = parts[0]
        let path = parts[1]
        let contentLength = lines.dropFirst().compactMap { line -> Int? in
            guard line.lowercased().hasPrefix("content-length:") else { return nil }
            return Int(line.dropFirst("content-length:".count).trimmingCharacters(in: .whitespaces))
        }.first ?? 0

        let prefix = "/u/\(token)"
        guard path == prefix || path.hasPrefix(prefix + "/") else {
            respond(client: client, code: 404, type: "text/plain; charset=utf-8", body: "not found"); return
        }
        let route = String(path.dropFirst(prefix.count))

        switch (method, route) {
        case ("GET", ""), ("GET", "/"):
            respond(client: client, code: 200, type: "text/html; charset=utf-8", body: photoHandler == nil ? pageHtml : Self.photoPage)
        case ("GET", "/list") where photoHandler == nil:
            let names = MusicStore.shared.trackNames
            let json = "[" + names.map { "\"\($0.replacingOccurrences(of: "\"", with: "\\\""))\"" }.joined(separator: ",") + "]"
            respond(client: client, code: 200, type: "application/json; charset=utf-8", body: json)
        case ("POST", "/upload") where photoHandler != nil:
            guard let photoHandler, contentLength > 0, contentLength <= 32 * 1024 * 1024 else {
                respond(client: client, code: 413, type: "text/plain; charset=utf-8", body: "照片需小于 32 MB")
                return
            }
            let idHeader = "x-upload-id:"
            let uploadId = lines.dropFirst().first { $0.lowercased().hasPrefix(idHeader) }
                .map { $0.dropFirst(idHeader.count).trimmingCharacters(in: .whitespaces) }
            if let uploadId, uploadId.range(of: "^[a-f0-9]{32}$", options: .regularExpression) == nil {
                respond(client: client, code: 400, type: "text/plain; charset=utf-8", body: "传图标识无效，请重新扫码")
                return
            }
            guard photoSlot.wait(timeout: .now()) == .success else {
                respond(client: client, code: 429, type: "text/plain; charset=utf-8", body: "电视正在保存另一张，请稍后再试")
                return
            }
            defer { photoSlot.signal() }
            var body = Data(buffer[end...])
            while body.count < contentLength {
                let n = chunk.withUnsafeMutableBytes { recv(client, $0.baseAddress, 4096, 0) }
                guard n > 0 else { break }
                body.append(contentsOf: chunk[..<n])
            }
            guard body.count == contentLength else {
                respond(client: client, code: 400, type: "text/plain; charset=utf-8", body: "照片数据未传完")
                return
            }
            // 手机可能在电视已入库后才断网。同一轮接收内，只返回上次回执，不能再次写 NAS。
            let digest = uploadId == nil ? "" : FnOsCrypto.sha256Hex(body)
            if let uploadId, let receipt = clientLock.withLock({ activeToken == token ? photoReceipts[uploadId] : nil }) {
                let same = digest == receipt.digest
                respond(client: client, code: same ? receipt.status : 400, type: "text/plain; charset=utf-8",
                        body: same ? receipt.message : "传图标识与原照片不匹配，请重新选择")
                return
            }
            let finished = DispatchSemaphore(value: 0)
            Task { @MainActor in
                defer { finished.signal() }
                guard self.clientLock.withLock({ self.activeToken == token }) else { return }
                let (status, message) = await photoHandler(body)
                if let uploadId, status == 200 || status == 409 {
                    self.clientLock.withLock {
                        if self.activeToken == token { self.photoReceipts[uploadId] = (digest, status, message) }
                    }
                }
                self.respond(client: client, code: status, type: "text/plain; charset=utf-8", body: message)
            }
            finished.wait()
        case ("POST", _) where photoHandler == nil && route.hasPrefix("/upload"):
            guard contentLength > 0 else {
                respond(client: client, code: 400, type: "text/plain; charset=utf-8", body: "empty"); return
            }
            guard contentLength <= 300 * 1024 * 1024 else {
                respond(client: client, code: 413, type: "text/plain; charset=utf-8", body: "too large"); return
            }
            var body = [UInt8](buffer[end...])
            while body.count < contentLength {
                let n = chunk.withUnsafeMutableBytes { recv(client, $0.baseAddress, 4096, 0) }
                if n <= 0 { break }
                body.append(contentsOf: chunk[0..<n])
            }
            guard body.count >= contentLength else {
                respond(client: client, code: 400, type: "text/plain; charset=utf-8", body: "incomplete"); return
            }
            let query = route.contains("?") ? String(route.split(separator: "?").last ?? "") : ""
            let rawName = query.split(separator: "&").compactMap { pair -> String? in
                guard pair.hasPrefix("name=") else { return nil }
                return String(pair.dropFirst(5)).removingPercentEncoding?.replacingOccurrences(of: "+", with: " ")
            }.first ?? "music.mp3"
            let name = MusicStore.sanitizeName(rawName.isEmpty ? "music.mp3" : rawName)
            let target = MusicStore.shared.dir.appendingPathComponent(name)
            let tmp = MusicStore.shared.dir.appendingPathComponent(name + ".uploading")
            try? FileManager.default.removeItem(at: tmp)
            FileManager.default.createFile(atPath: tmp.path, contents: nil)
            guard let handle = FileHandle(forWritingAtPath: tmp.path) else {
                respond(client: client, code: 500, type: "text/plain; charset=utf-8", body: "write failed"); return
            }
            handle.write(Data(body[0..<contentLength]))
            try? handle.close()
            try? FileManager.default.removeItem(at: target)
            try? FileManager.default.moveItem(at: tmp, to: target)
            DispatchQueue.main.async { MusicStore.shared.refresh() }
            respond(client: client, code: 200, type: "text/plain; charset=utf-8", body: "OK")
        default:
            respond(client: client, code: 404, type: "text/plain; charset=utf-8", body: "not found")
        }
    }

    private static func headerEnd(in bytes: [UInt8]) -> Int? {
        guard bytes.count >= 4 else { return nil }
        for i in 0...(bytes.count - 4) {
            if bytes[i] == 13, bytes[i + 1] == 10, bytes[i + 2] == 13, bytes[i + 3] == 10 {
                return i + 4
            }
        }
        return nil
    }

    private func respond(client: Int32, code: Int, type: String, body: String) {
        let bytes = [UInt8](body.utf8)
        let head = "HTTP/1.1 \(code) \(code == 200 ? "OK" : "ERR")\r\n"
            + "Content-Type: \(type)\r\nContent-Length: \(bytes.count)\r\nConnection: close\r\n\r\n"
        var data = [UInt8](head.utf8)
        data.append(contentsOf: bytes)
        data.withUnsafeBytes { bytes in
            guard let pointer = bytes.baseAddress else { return }
            var offset = 0
            while offset < bytes.count {
                let count = send(client, pointer.advanced(by: offset), bytes.count - offset, 0)
                guard count > 0 else { return }
                offset += count
            }
        }
    }

    private static func lanAddresses() -> [String] {
        var result = Set<String>()
        var ifaddr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddr) == 0, let first = ifaddr else { return [] }
        defer { freeifaddrs(ifaddr) }
        var ptr: UnsafeMutablePointer<ifaddrs>? = first
        while let p = ptr {
            defer { ptr = p.pointee.ifa_next }
            let flags = p.pointee.ifa_flags
            guard (flags & UInt32(IFF_UP)) != 0, (flags & UInt32(IFF_LOOPBACK)) == 0 else { continue }
            guard let addr = p.pointee.ifa_addr, addr.pointee.sa_family == sa_family_t(AF_INET) else { continue }
            var sin = sockaddr_in()
            memcpy(&sin, UnsafeRawPointer(addr), MemoryLayout<sockaddr_in>.size)
            let cstr = inet_ntoa(sin.sin_addr)
            guard let cstr else { continue }
            let ip = String(cString: cstr)
            if isSiteLocal(ip) { result.insert(ip) }
        }
        return result.sorted()
    }

    private static func isSiteLocal(_ ip: String) -> Bool {
        if ip.hasPrefix("192.168.") || ip.hasPrefix("10.") { return true }
        if ip.hasPrefix("172.") {
            let second = ip.split(separator: ".").dropFirst().first.flatMap { Int($0) } ?? 0
            return (16...31).contains(second)
        }
        return false
    }

    private static let photoPage = """
        <!doctype html><html lang="zh"><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <title>NasPhotoTV · 手机传图</title>
        <style>body{font:18px system-ui;background:#06131e;color:#f5f7fa;max-width:35rem;margin:auto;padding:2rem}
        button,input{font:inherit;margin-top:1rem}button{padding:.7rem 1.4rem}p{line-height:1.6}</style>
        <h1>手机传图</h1><p>选择照片上传，原图保存到电视已连接的飞牛 NAS。</p>
        <input id="photo" type="file" accept="image/jpeg,image/png,image/webp,image/heic,image/heif" multiple>
        <br><button id="send">开始上传</button>
        <button id="imported" hidden>已核对入库，继续下一张</button>
        <p id="status" role="status"></p>
        <script>
        const picker=document.querySelector('#photo'), button=document.querySelector('#send');
        const imported=document.querySelector('#imported'), status=document.querySelector('#status');
        let next=0, uploadId=null;
        function reset(){
          next=0;uploadId=null;imported.hidden=true;
          button.textContent='开始上传';status.textContent='';
        }
        picker.onclick=event=>{
          if(uploadId&&!confirm('重新选图会清除本批进度。请先核对已入库的照片，避免重复上传。'))event.preventDefault();
        };
        picker.onchange=reset;
        button.onclick=()=>{
          if(!imported.hidden){
            if(!confirm('已在飞牛相册确认这张照片未入库吗？重传已入库的照片可能造成重复。'))return;
            uploadId=null;
          }
          return sendBatch();
        };
        imported.onclick=()=>{next++;uploadId=null;return sendBatch()};
        async function sendBatch(){
          const photos=picker.files;
          if(!photos.length){status.textContent='请先选择照片';return}
          button.disabled=true;picker.disabled=true;imported.hidden=true;
          button.textContent='正在上传';
          try{
            while(next<photos.length){
              const photo=photos[next];
              const progress='第 '+(next+1)+' / '+photos.length+' 张（'+photo.name+'）';
              status.textContent='正在保存'+progress;
              if(!uploadId)uploadId=Array.from(crypto.getRandomValues(new Uint8Array(16)),b=>b.toString(16).padStart(2,'0')).join('');
              const response=await fetch('./upload',{method:'POST',body:photo,
                headers:{'Content-Type':'application/octet-stream','X-Upload-Id':uploadId}});
              const message=await response.text();
              if(response.status===409){
                status.textContent=progress+'入库待核对。请在飞牛相册查找原图，避免重复上传。';
                button.textContent='已核对未入库，重传这张';imported.hidden=false;
                return;
              }
              if(response.status!==200){
                const closed=response.status===404||response.status===410;
                status.textContent=progress+'。'+(closed?'链接已失效，请先核对相册再重新扫码。':message);
                button.textContent='从这张重试';
                return;
              }
              next++;uploadId=null;
            }
            const count=next;
            picker.value='';reset();
            status.textContent='已保存 '+count+' 张到飞牛 NAS';
          }catch(error){
            status.textContent='第 '+(next+1)+' 张未收到回执。保持电视接收页打开，恢复网络后在此重试。';
            button.textContent='从这张重试';
          }finally{button.disabled=false;picker.disabled=false}
        }
        </script></html>
        """

    /// 与 Android `pageHtml()` 文案一致（用浏览器打开后上传一个音频文件）。
    private var pageHtml: String {
        """
        <!doctype html><html lang="zh"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <title>NAS Photo TV · 上传背景音乐</title>
        <style>body{font-family:-apple-system,sans-serif;background:#06131e;color:#f5f7fa;padding:32px;max-width:640px;margin:auto}
        h1{font-size:26px}p{color:#a9b0be;line-height:1.7}button{background:#31b6ed;color:#06131e;border:0;border-radius:12px;
        padding:14px 28px;font-size:18px;font-weight:600;margin-top:16px}input{margin-top:16px}#s{margin-top:16px;color:#a9b0be}</style></head>
        <body><h1>上传背景音乐</h1>
        <p>选择手机里的一个音频文件（mp3 / m4a / aac / flac / wav），上传后会自动成为电视幻灯片背景音乐（循环播放）。</p>
        <input id="f" type="file" accept="audio/*"><br><button onclick="up()">上传</button><div id="s"></div>
        <div id="l"></div>
        <script>
        function show(t){document.getElementById('s').textContent=t}
        async function list(){try{const r=await fetch('./list');const a=await r.json();
        document.getElementById('l').innerHTML=a.length?'已有：<ul>'+a.map(x=>'<li>'+x+'</li>').join('')+'</ul>':'还没有上传过音乐'}catch(e){}}
        async function up(){const f=document.getElementById('f').files[0];if(!f){show('请先选择文件');return}
        show('上传中… '+(f.size/1048576).toFixed(1)+'MB');
        try{const r=await fetch('./upload?name='+encodeURIComponent(f.name),{method:'POST',body:f,headers:{'Content-Type':'application/octet-stream'}});
        if(!r.ok)throw new Error(await r.text());show('上传成功：'+f.name);list()}catch(e){show('失败：'+e.message)}}
        list()</script></body></html>
        """
    }
}

// MARK: - 循环播放（对标 Android SlideshowMusicEffect）

final class MusicPlayer: ObservableObject {

    private var player: AVAudioPlayer?

    @discardableResult
    func play(url: URL, volume: Double) -> Bool {
        stop()
        guard FileManager.default.fileExists(atPath: url.path) else { return false }
        do {
            let p = try AVAudioPlayer(contentsOf: url)
            p.numberOfLoops = -1
            p.volume = Float(min(max(volume, 0), 1))
            guard p.prepareToPlay(), p.play() else { return false }
            player = p
            return true
        } catch {
            return false
        }
    }

    func stop() {
        player?.stop()
        player = nil
    }
}
