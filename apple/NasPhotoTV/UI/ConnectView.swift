import SwiftUI

/// 连接页：填 NAS 地址 + 账号，测试连接；两步验证时输入 6 位动态码。
/// 交互对齐 Android 端 `ConnectionScreen.kt`（密码登录 → 挑战动态码 → 会话转正）。
struct ConnectView: View {

    @ObservedObject var settings: AppSettings
    let allowAutoReconnect: Bool
    var onConnected: (FnOsRepository) -> Void

    @State private var testedAccess: FnOsAccess?
    @State private var repository: FnOsRepository?
    @State private var testing = false
    @State private var message = ""
    @State private var isError = false
    @State private var verified = false
    @State private var twoFactorActive = false
    @State private var twoFactorCode = ""
    @State private var submittingCode = false
    @State private var scanning = false
    @State private var discovered: [LanNasDevice] = []
    @FocusState private var focusedId: String?

    var body: some View {
        VStack(alignment: .leading, spacing: Tv.Dimen.spaceM) {
            VStack(alignment: .leading, spacing: Tv.Dimen.spaceXs) {
                Text("NAS Photo TV")
                    .font(.system(size: Tv.Font.display, weight: .bold))
                    .foregroundColor(Tv.Color.textPrimary)
                Text("在 Apple TV 上看飞牛 NAS 里的照片 · 局域网直连原片")
                    .font(.system(size: Tv.Font.body))
                    .foregroundColor(Tv.Color.textSecondary)
            }

            HStack(spacing: Tv.Dimen.spaceM) {
                field(label: "NAS 地址（IP、域名或 URL）", text: $settings.host, placeholder: "192.168.1.10", width: 540)
                field(label: "端口", text: portText, placeholder: "5667", width: 160)
            }
            HStack(spacing: Tv.Dimen.spaceM) {
                field(label: "账号", text: $settings.username, placeholder: "admin", width: 300)
                secureField(label: "密码", text: $settings.password, placeholder: "••••••••", width: 300)
                field(label: "访问码（未启用留空）", text: $settings.accessCode, placeholder: "", width: 300)
            }

            HStack(spacing: Tv.Dimen.spaceL) {
                Button(action: { Task { await test() } }) {
                    Text(testing ? "连接中…" : "测试连接")
                        .font(.system(size: Tv.Font.body, weight: .semibold))
                        .padding(.horizontal, Tv.Dimen.spaceL)
                        .padding(.vertical, Tv.Dimen.spaceS)
                        .background(Capsule().fill(Tv.Color.accent))
                        .foregroundColor(Tv.Color.bg)
                }
                .buttonStyle(TvRemoteButtonStyle())
                .focused($focusedId, equals: "test")
                .tvFocus(focusedId == "test")
                .disabled(testing || submittingCode)

                Button(action: { Task { await connect() } }) {
                    Text("进入相册")
                        .font(.system(size: Tv.Font.body, weight: .semibold))
                        .padding(.horizontal, Tv.Dimen.spaceL)
                        .padding(.vertical, Tv.Dimen.spaceS)
                        .background(Capsule().fill(Tv.Color.surfaceHigh))
                        .foregroundColor(Tv.Color.textPrimary)
                }
                .buttonStyle(TvRemoteButtonStyle())
                .focused($focusedId, equals: "connect")
                .tvFocus(focusedId == "connect")
                .disabled(testing || submittingCode)
            }
            .padding(.top, Tv.Dimen.spaceXs)

            if !message.isEmpty {
                Text(message)
                    .font(.system(size: Tv.Font.caption))
                    .foregroundColor(isError ? Tv.Color.danger : Tv.Color.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }

            if twoFactorActive {
                HStack(spacing: Tv.Dimen.spaceM) {
                    Text("两步验证：输入飞牛 App 上的 6 位动态码")
                        .font(.system(size: Tv.Font.body))
                        .foregroundColor(Tv.Color.textPrimary)
                    TextField("6 位动态码", text: $twoFactorCode)
                        .font(.system(size: Tv.Font.body, weight: .semibold, design: .monospaced))
                        .frame(width: 200)
                        .focused($focusedId, equals: "two-factor-code")
                        .tvFocus(focusedId == "two-factor-code")
                        .onChange(of: twoFactorCode) { _, value in
                            twoFactorCode = String(value.filter { "0123456789".contains($0) }.prefix(6))
                        }
                    Button(action: { Task { await submitCode() } }) {
                        Text(submittingCode ? "验证中…" : "验证")
                            .padding(.horizontal, Tv.Dimen.spaceL)
                            .padding(.vertical, Tv.Dimen.spaceS)
                            .background(Capsule().fill(Tv.Color.accentAlt))
                            .foregroundColor(.white)
                    }
                    .buttonStyle(TvRemoteButtonStyle())
                    .focused($focusedId, equals: "verify-code")
                    .tvFocus(focusedId == "verify-code")
                    .disabled(testing || submittingCode || twoFactorCode.count != 6)
                }
                .padding(Tv.Dimen.spaceM)
                .background(RoundedRectangle(cornerRadius: Tv.Dimen.radiusM).fill(Tv.Color.surfaceSoft))
                .onAppear { focusedId = "two-factor-code" }
            }

            discoverySection

            Spacer()
        }
        .padding(Tv.Dimen.screenPadding)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .task { await scan() }
        .task {
            if allowAutoReconnect, settings.autoReconnect, settings.isConfigured { await connect() }
        }
        .onChange(of: settings.access) { _, _ in resetConnection() }
        .onExitCommand(perform: twoFactorActive && !submittingCode ? cancelTwoFactor : nil)
        .onDisappear { resetConnection() }
    }

    // MARK: - 局域网发现（对标 Android LanDiscoverySection）

    private var discoverySection: some View {
        VStack(alignment: .leading, spacing: Tv.Dimen.spaceS) {
            HStack(spacing: Tv.Dimen.spaceM) {
                Text("局域网设备")
                    .font(.system(size: Tv.Font.cardTitle, weight: .semibold))
                    .foregroundColor(Tv.Color.textPrimary)
                if scanning {
                    Text("正在搜索局域网内的飞牛 NAS…")
                        .font(.system(size: Tv.Font.caption))
                        .foregroundColor(Tv.Color.textSecondary)
                } else if discovered.isEmpty {
                    Text("没有自动发现设备")
                        .font(.system(size: Tv.Font.caption))
                        .foregroundColor(Tv.Color.textSecondary)
                } else {
                    Text("发现 \(discovered.count) 台设备 · 选择后自动填入地址")
                        .font(.system(size: Tv.Font.caption))
                        .foregroundColor(Tv.Color.textSecondary)
                }
                Spacer()
                Button("重新搜索") { Task { await scan() } }
                    .buttonStyle(.plain)
                    .font(.system(size: Tv.Font.caption))
                    .foregroundColor(Tv.Color.accent)
                    .disabled(scanning)
                    .focused($focusedId, equals: "rescan")
                    .tvFocus(focusedId == "rescan")
            }
            if !discovered.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: Tv.Dimen.spaceS) {
                        ForEach(discovered) { device in
                            Button {
                                settings.host = device.host
                                settings.port = device.port
                            } label: {
                                HStack(spacing: Tv.Dimen.spaceS) {
                                    Image(systemName: "server.rack")
                                        .font(.system(size: 22))
                                        .foregroundColor(Tv.Color.accent)
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(device.fnOsCertificate ? "飞牛 NAS" : "局域网设备")
                                            .font(.system(size: Tv.Font.cardTitle))
                                            .foregroundColor(Tv.Color.textPrimary)
                                        Text("\(device.host):\(device.port)")
                                            .font(.system(size: Tv.Font.tiny))
                                            .foregroundColor(Tv.Color.textTertiary)
                                    }
                                    Text("选择")
                                        .font(.system(size: Tv.Font.caption))
                                        .foregroundColor(Tv.Color.accent)
                                }
                                .padding(.horizontal, Tv.Dimen.spaceM)
                                .padding(.vertical, Tv.Dimen.spaceS)
                                .background(RoundedRectangle(cornerRadius: Tv.Dimen.radiusM).fill(Tv.Color.surface))
                            }
                            .buttonStyle(.plain)
                            .focused($focusedId, equals: "lan-\(device.id)")
                            .tvFocus(focusedId == "lan-\(device.id)")
                        }
                    }
                }
            } else if !scanning {
                Text("确认电视和 NAS 在同一网络，或手动填写地址。")
                    .font(.system(size: Tv.Font.tiny))
                    .foregroundColor(Tv.Color.textTertiary)
            }
        }
        .padding(.top, Tv.Dimen.spaceS)
    }

    private func scan() async {
        guard !scanning else { return }
        scanning = true
        defer { scanning = false }
        discovered = await LanNasDiscovery.discover()
    }

    private var portText: Binding<String> {
        Binding(
            get: { String(settings.port) },
            set: { settings.port = Int($0) ?? 5667 },
        )
    }

    private func field(label: String, text: Binding<String>, placeholder: String, width: CGFloat) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(label)
                .font(.system(size: Tv.Font.caption))
                .foregroundColor(Tv.Color.textSecondary)
            TextField(placeholder, text: text)
                .font(.system(size: Tv.Font.body))
                .frame(width: width)
                .focused($focusedId, equals: label)
                .tvFocus(focusedId == label)
        }
    }

    private func secureField(label: String, text: Binding<String>, placeholder: String, width: CGFloat) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(label)
                .font(.system(size: Tv.Font.caption))
                .foregroundColor(Tv.Color.textSecondary)
            SecureField(placeholder, text: text)
                .font(.system(size: Tv.Font.body))
                .frame(width: width)
                .focused($focusedId, equals: label)
                .tvFocus(focusedId == label)
        }
    }

    // MARK: - 动作

    private func currentAccess() -> FnOsAccess { settings.access }

    private func isCurrent(_ candidate: FnOsRepository) -> Bool {
        !Task.isCancelled && candidate === repository && candidate.isActive && candidate.access == currentAccess()
    }

    @discardableResult
    private func test() async -> FnOsRepository? {
        guard !testing, !submittingCode else { return nil }
        let access = currentAccess()
        guard !access.baseUrl.isEmpty, !access.username.isEmpty, !access.password.isEmpty else {
            isError = true
            message = "请填写有效的 NAS 地址、账号和密码"
            return nil
        }
        verified = false
        isError = false
        message = "正在连接 \(access.baseUrl)…"
        // 凭据变了就换新会话（旧 WebSocket 一并关闭）
        if repository == nil || testedAccess != access {
            repository?.close()
            repository = FnOsRepository(access: access)
            testedAccess = access
        }
        guard let repository else { return nil }
        testing = true
        defer { if self.repository === repository { testing = false } }
        let result = await repository.probe()
        guard isCurrent(repository) else { return nil }
        if result.ok {
            verified = true
            twoFactorActive = false
            isError = false
            message = "连接成功（\(result.latencyMs)ms）· 照片 \(result.stats?.photoCount ?? 0) 张 / 视频 \(result.stats?.videoCount ?? 0) 个，按「进入相册」开始浏览"
            return repository
        } else if result.twoFactor != nil {
            twoFactorActive = true
            isError = false
            message = "该账号已开启两步验证：请输入飞牛 App 上的 6 位动态码"
        } else {
            twoFactorActive = false
            isError = true
            message = result.error ?? "连接失败"
        }
        return nil
    }

    private func connect() async {
        guard !testing, !submittingCode else { return }
        if twoFactorActive {
            isError = true
            message = "两步验证未完成：请先输入 6 位动态码"
            focusedId = "two-factor-code"
            return
        }
        // 自动重连在测试期间可能已换号。只允许这次操作实际核验的连接进入首页。
        let candidate = verified && testedAccess == currentAccess() ? repository : await test()
        guard let candidate, isCurrent(candidate) else { return }
        self.repository = nil
        testedAccess = nil
        onConnected(candidate)
    }

    private func submitCode() async {
        guard let repository, isCurrent(repository), !testing, !submittingCode, twoFactorActive,
              twoFactorCode.count == 6 else { return }
        submittingCode = true
        defer { if self.repository === repository { submittingCode = false } }
        do {
            try await repository.verifyTwoFactor(twoFactorCode)
            guard isCurrent(repository) else { return }
            verified = true
            twoFactorActive = false
            isError = false
            message = "两步验证通过，按「进入相册」开始浏览"
            focusedId = "connect"
        } catch {
            guard isCurrent(repository) else { return }
            isError = true
            message = FnOsApi.describe(error, access: currentAccess())
            focusedId = "two-factor-code"
        }
    }

    private func cancelTwoFactor() {
        resetConnection()
        focusedId = "test"
    }

    private func resetConnection() {
        repository?.close()
        repository = nil
        testing = false
        submittingCode = false
        testedAccess = nil
        verified = false
        twoFactorActive = false
        twoFactorCode = ""
        isError = false
        message = ""
    }
}
