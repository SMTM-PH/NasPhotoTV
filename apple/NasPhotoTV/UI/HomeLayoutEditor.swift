import SwiftUI

struct HomeLayoutEditor: View {
    @State var draft: HomeLayout
    let save: (HomeLayout) -> Void
    let cancel: () -> Void
    @State private var warning = false
    @FocusState private var focus: String?

    var body: some View {
        VStack(alignment: .leading, spacing: Tv.Dimen.spaceM) {
            Text("自定义首页").font(.system(size: Tv.Font.section, weight: .bold))
            Text(warning ? "请至少保留一个栏目" : "上下选择栏目，按确定显示或隐藏，左右调整优先级。第 1 位优先打开。")
                .foregroundStyle(warning ? Tv.Color.accent : Tv.Color.textSecondary)
            ForEach(draft.order) { item in
                let rank = draft.tabs.firstIndex(of: item)
                Button {
                    warning = !draft.toggle(item)
                } label: {
                    HStack(spacing: Tv.Dimen.spaceM) {
                        Text(item == .gallery ? "时间 · 图库" : item.rawValue)
                        Spacer()
                        if focus == item.id {
                            Text(hint(rank)).foregroundStyle(Tv.Color.textSecondary)
                        }
                        Text(rank.map { "第 \($0 + 1) 位显示" } ?? "已隐藏")
                            .foregroundStyle(rank == nil ? Tv.Color.textSecondary : Tv.Color.accent)
                    }
                    .padding(.horizontal, Tv.Dimen.spaceL).padding(.vertical, Tv.Dimen.spaceS)
                    .background(Tv.Color.surface, in: RoundedRectangle(cornerRadius: Tv.Dimen.radiusM))
                }
                .buttonStyle(TvRemoteButtonStyle())
                .focused($focus, equals: item.id)
                .tvFocus(focus == item.id)
                .onMoveCommand { direction in
                    if direction == .left || direction == .right {
                        draft.move(item, by: direction == .left ? -1 : 1)
                        focus = item.id
                    } else if let current = draft.order.firstIndex(of: item) {
                        let next = current + (direction == .up ? -1 : 1)
                        if draft.order.indices.contains(next) { focus = draft.order[next].id }
                        else if next == draft.order.count { focus = "save" }
                    }
                }
            }
            HStack(spacing: Tv.Dimen.spaceM) {
                action("保存并返回", "save") { save(draft) }
                action("恢复默认", "reset") { draft = HomeLayout(); warning = false }
                action("取消", "cancel", cancel)
            }
        }
        .font(.system(size: Tv.Font.body, weight: .semibold))
        .foregroundStyle(Tv.Color.textPrimary)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .padding(.horizontal, Tv.Dimen.screenPadding * 3)
        .background(Tv.Color.bg.ignoresSafeArea())
        .onAppear { focus = draft.order.first?.id }
        .onExitCommand(perform: cancel)
    }

    private func hint(_ rank: Int?) -> String {
        guard let rank else { return "按确定显示后可排序" }
        if draft.tabs.count == 1 { return "至少保留一栏" }
        if rank == 0 { return "降低优先级 →" }
        if rank == draft.tabs.count - 1 { return "← 提高优先级" }
        return "← 提高优先级    降低优先级 →"
    }

    private func action(_ name: String, _ id: String, _ perform: @escaping () -> Void) -> some View {
        Button(action: perform) {
            Text(name).padding(Tv.Dimen.spaceM)
                .background(Tv.Color.surface, in: RoundedRectangle(cornerRadius: Tv.Dimen.radiusM))
        }
        .buttonStyle(TvRemoteButtonStyle())
        .focused($focus, equals: id)
        .tvFocus(focus == id)
    }
}
