import SwiftUI

struct EngineListView: View {
    let engines: [EngineMetadata]
    let selectedIndex: Int
    @ObservedObject var telemetryStore: TelemetryStore
    let onSelect: (Int) -> Void

    @State private var query: String = ""

    private var filtered: [EngineMetadata] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return engines }
        return engines.filter {
            $0.name.localizedCaseInsensitiveContains(q) ||
                $0.blurb.localizedCaseInsensitiveContains(q)
        }
    }

    var body: some View {
        VStack(spacing: 8) {
            HStack(spacing: 8) {
                Image(systemName: "magnifyingglass")
                    .foregroundColor(FiringColors.textSecondary)
                TextField("Search \(engines.count) engines…", text: $query)
                    .foregroundColor(FiringColors.textPrimary)
                    .autocorrectionDisabled()
                if !query.isEmpty {
                    Button { query = "" } label: {
                        Image(systemName: "xmark.circle.fill")
                            .foregroundColor(FiringColors.textSecondary)
                    }
                }
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 10)
            .background(FiringColors.surfaceElevated)
            .overlay(RoundedRectangle(cornerRadius: 12).stroke(FiringColors.outline, lineWidth: 1))
            .cornerRadius(12)

            ScrollView {
                LazyVStack(spacing: 6) {
                    ForEach(filtered) { engine in
                        let selected = engine.index == selectedIndex
                        Button {
                            onSelect(engine.index)
                        } label: {
                            HStack(alignment: .center, spacing: 8) {
                                Text(String(format: "%02d", engine.index + 1))
                                    .font(.system(size: 11, weight: .medium, design: .monospaced))
                                    .foregroundColor(selected ? FiringColors.cyan : FiringColors.textMuted)
                                    .frame(width: 24, alignment: .leading)

                                VStack(alignment: .leading, spacing: 3) {
                                    HStack(spacing: 6) {
                                        Text(engine.name)
                                            .font(.system(size: 15, weight: .semibold))
                                            .foregroundColor(FiringColors.textPrimary)
                                            .lineLimit(1)
                                        if selected && telemetryStore.snapshot.switchingEngine {
                                            ProgressView()
                                                .scaleEffect(0.7)
                                                .tint(FiringColors.cyan)
                                        }
                                    }
                                    Text(engine.blurb)
                                        .font(.system(size: 12))
                                        .foregroundColor(FiringColors.textSecondary)
                                        .lineLimit(2)
                                        .multilineTextAlignment(.leading)

                                    HStack(spacing: 6) {
                                        SpecChip(text: engine.displacementLabel, color: FiringColors.textSecondary)
                                        SpecChip(text: "\(Int(engine.redline.rounded())) rpm", color: FiringColors.amber)
                                        if let blown = engine.blownLabel {
                                            SpecChip(text: blown, color: FiringColors.cyan)
                                        }
                                        if engine.propeller {
                                            SpecChip(text: "PROP", color: FiringColors.green)
                                        }
                                    }
                                }
                                Spacer(minLength: 0)
                            }
                            .padding(.horizontal, 12)
                            .padding(.vertical, 10)
                            .background(selected ? FiringColors.cyanDim.opacity(0.55) : FiringColors.surface)
                            .overlay(
                                RoundedRectangle(cornerRadius: 12)
                                    .stroke(selected ? FiringColors.cyan : FiringColors.outline, lineWidth: selected ? 1.5 : 1)
                            )
                            .cornerRadius(12)
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
        }
    }
}

private struct SpecChip: View {
    let text: String
    let color: Color
    var body: some View {
        Text(text)
            .font(.system(size: 10, weight: .semibold, design: .monospaced))
            .foregroundColor(color)
            .padding(.horizontal, 6)
            .padding(.vertical, 1)
            .background(color.opacity(0.14))
            .cornerRadius(5)
    }
}
