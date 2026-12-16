import SwiftUI

/// "Cast": a sideways row of round photos (a person placeholder when there is none), each with
/// the name and, under it, the character (or "Director").
struct CastRow: View {
    let people: [Person]
    /// Shows a name (translated when titles are).
    var name: (String) -> String = { $0 }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(L("cast_title"))
                .font(.app(.headline))
                .padding(.horizontal, 16)
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 14) {
                    ForEach(people) { person in
                        VStack(spacing: 6) {
                            CachedImage(url: person.image, placeholder: "person.fill", alignment: .top)
                                .frame(width: 76, height: 76)
                                .background(Theme.cardHigh)
                                .clipShape(Circle())
                            Text(name(person.name))
                                .font(.app(.caption, .semibold))
                                .lineLimit(2)
                                .multilineTextAlignment(.center)
                            if let role = person.role {
                                Text(role)
                                    .font(.app(.caption2))
                                    .foregroundStyle(.secondary)
                                    .lineLimit(2)
                                    .multilineTextAlignment(.center)
                            }
                        }
                        .frame(width: 86)
                    }
                }
                .padding(.horizontal, 16)
            }
        }
    }
}
