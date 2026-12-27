import SwiftUI
import UIKit

@main
struct FiringOrderApp: App {
    @StateObject private var viewModel = FiringOrderViewModel()
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            CockpitView(viewModel: viewModel, telemetryStore: viewModel.telemetryStore)
                .preferredColorScheme(.dark)
                .onAppear {
                    UIApplication.shared.isIdleTimerDisabled = true
                    viewModel.startAudio()
                }
                .onChange(of: scenePhase) { phase in
                    switch phase {
                    case .active:
                        UIApplication.shared.isIdleTimerDisabled = true
                        viewModel.startAudio()
                    case .background:
                        UIApplication.shared.isIdleTimerDisabled = false
                        viewModel.stopAudio()
                    default:
                        break
                    }
                }
        }
    }
}
