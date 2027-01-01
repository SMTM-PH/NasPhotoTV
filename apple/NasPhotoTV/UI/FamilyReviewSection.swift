import SwiftUI

struct FamilyReviewSection: View {
    let memories: [FamilyReview]
    let status: String
    var focus: FocusState<String?>.Binding
    var chooseAlbums: () -> Void
    var onRetry: () -> Void
    var onPlay: (UUID) -> Void
    var canRetry: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: Tv.Dimen.spaceS) {
            HStack(spacing: Tv.Dimen.spaceM) {
                Text("家庭回顾")
                    .font(.system(size: Tv.Font.section, weight: .bold))
                    .foregroundStyle(Tv.Color.textPrimary)
                Spacer()
                action("选择展示相册", icon: "rectangle.stack", key: "family-albums", perform: chooseAlbums)
            }
            if memories.isEmpty {
                HStack(spacing: Tv.Dimen.spaceM) {
                    Text(status.isEmpty ? "往年这段时间没有符合条件的照片" : status)
                        .font(.system(size: Tv.Font.body))
                        .foregroundStyle(Tv.Color.textSecondary)
                    if canRetry {
                        action("重试", icon: "arrow.clockwise", key: "family-retry", perform: onRetry)
                    }
                }
            } else {
                HStack(spacing: Tv.Dimen.spaceM) {
                    ForEach(memories) { memory in card(memory) }
                }
            }
        }
    }

    private func action(_ title: String, icon: String, key: String, perform: @escaping () -> Void) -> some View {
        Button(action: perform) {
            Label(title, systemImage: icon)
                .font(.system(size: Tv.Font.body, weight: .semibold))
                .padding(Tv.Dimen.spaceS)
                .background(Tv.Color.surface, in: RoundedRectangle(cornerRadius: Tv.Dimen.radiusM))
        }
        .buttonStyle(TvRemoteButtonStyle())
        .focused(focus, equals: key)
        .tvFocus(focus.wrappedValue == key)
    }

    private func card(_ memory: FamilyReview) -> some View {
        Button { onPlay(memory.playbackID) } label: {
            HStack(spacing: Tv.Dimen.spaceM) {
                if let photo = memory.items.first {
                    RemoteImage(url: photo.thumbnailUrl.isEmpty ? photo.url : photo.thumbnailUrl)
                        .id(memory.playbackID)
                        .frame(width: Tv.Dimen.spaceXl * 3, height: Tv.Dimen.spaceXl * 2)
                        .clipShape(RoundedRectangle(cornerRadius: Tv.Dimen.radiusM))
                        .accessibilityHidden(true)
                }
                VStack(alignment: .leading, spacing: Tv.Dimen.spaceXs) {
                    Text(memory.title).font(.system(size: Tv.Font.cardTitle, weight: .semibold))
                        .foregroundStyle(Tv.Color.textPrimary)
                    Text("\(memory.items.count) 张照片")
                        .font(.system(size: Tv.Font.caption))
                        .foregroundStyle(Tv.Color.textSecondary)
                }
                Spacer()
                Image(systemName: "play.fill").foregroundStyle(Tv.Color.accent).accessibilityHidden(true)
            }
            .padding(Tv.Dimen.spaceS)
            .background(Tv.Color.surface, in: RoundedRectangle(cornerRadius: Tv.Dimen.radiusM))
        }
        .buttonStyle(TvRemoteButtonStyle())
        .focused(focus, equals: memory.id)
        .tvFocus(focus.wrappedValue == memory.id)
        .accessibilityHint("开始放映")
    }
}
