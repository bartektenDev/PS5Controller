import SwiftUI

/// A payload that ships inside the app (the files live in the extras folder).
struct Package: Identifiable {
    let file: String        // file name without ".elf"
    let name: String
    let detail: String
    let symbol: String

    var id: String { file }
    var url: URL? { Bundle.main.url(forResource: file, withExtension: "elf") }

    var size: String? {
        guard let url, let bytes = try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize else { return nil }
        return Int64(bytes).formatted(.byteCount(style: .file))
    }

    static let essential: [Package] = [
        Package(file: "pldmgr_v0.6.6", name: "Payload Manager 0.6.6",
                detail: "Manage and launch payloads from a web page.", symbol: "square.stack.3d.up.fill"),
        Package(file: "kstuff-ng-1.04", name: "kstuff-ng 1.04",
                detail: "Kernel patches that many homebrew apps need.", symbol: "cpu.fill"),
        Package(file: "ftpsrv-ps5", name: "FTP Server",
                detail: "Browse the PS5's files. Used by the FTP screen.", symbol: "folder.fill"),
        Package(file: "shadowmountplus", name: "ShadowMount+",
                detail: "Finds and mounts your game folders and images.", symbol: "externaldrive.fill"),
        Package(file: "ps5upload", name: "PS5 Upload",
                detail: "Receives fast transfers from the PS5 Upload computer app.", symbol: "arrow.up.circle.fill"),
        Package(file: "bfpilot", name: "BFpilot",
                detail: "File manager you use from a web browser.", symbol: "globe"),
    ]

    static let more: [Package] = [
        Package(file: "ps5-client", name: "Remote Service",
                detail: "Lets this phone act as a controller.", symbol: "gamecontroller.fill"),
        Package(file: "GhosttoothAPI", name: "Ghosttooth",
                detail: "Bluetooth pairing service.", symbol: "dot.radiowaves.left.and.right"),
        Package(file: "patch-bundle-loader-prospero_gta6_mods", name: "GTA 6 Mods Loader",
                detail: "Loads the GTA 6 patch bundle.", symbol: "wrench.and.screwdriver.fill"),
        Package(file: "airplay-installer", name: "AirPlay",
                detail: "Stream from an Apple device to the PS5. Needs elfldr 0.25 or newer.", symbol: "airplayvideo"),
        Package(file: "liveshell", name: "LiveShell",
                detail: "Animated wallpapers and profile pictures on the PS5 home screen.", symbol: "sparkles.tv.fill"),
        Package(file: "ytps5", name: "YouTube Mod (ytps5)",
                detail: "YouTube app mod with ad block, SponsorBlock and extra settings.", symbol: "play.rectangle.fill"),
    ]
}

/// The recommended payloads, each one tap away from the selected PS5.
struct EssentialsScreen: View {
    @EnvironmentObject private var link: ConsoleLink
    var onClose: () -> Void

    private enum Outcome { case sent, failed }

    @State private var sending: String?
    @State private var outcomes: [String: Outcome] = [:]
    @State private var error: String?

    var body: some View {
        NavigationStack {
            List {
                Section {
                    if link.consoleIP.isEmpty {
                        Label("No PS5 selected. Use Scan Network first.", systemImage: "exclamationmark.triangle")
                            .foregroundStyle(.orange)
                    } else {
                        Label("Sends to \(link.consoleIP)", systemImage: "gamecontroller")
                    }
                    if let error {
                        Text(error).font(.footnote).foregroundStyle(.red)
                    }
                }

                Section {
                    ForEach(Package.essential) { row($0) }
                } header: {
                    Text("Highly recommended")
                } footer: {
                    Text("The ELF loader has to be running on the PS5 to receive these.")
                }

                Section("More") {
                    ForEach(Package.more) { row($0) }
                }
            }
            .navigationTitle("Essential Packages")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Done", action: onClose).bold()
                }
            }
        }
        .tint(.hackCyan)
        .padding(.top, 44)
    }

    private func row(_ package: Package) -> some View {
        HStack(spacing: 12) {
            Image(systemName: package.symbol)
                .foregroundStyle(Color.hackCyan)
                .frame(width: 26)

            VStack(alignment: .leading, spacing: 2) {
                Text(package.name).font(.headline)
                Text(package.detail).font(.caption).foregroundStyle(.secondary)
                switch outcomes[package.id] {
                case .sent:
                    Label("Sent", systemImage: "checkmark.circle.fill").font(.caption).foregroundStyle(.green)
                case .failed:
                    Label("Failed", systemImage: "xmark.circle.fill").font(.caption).foregroundStyle(.red)
                case nil:
                    if let size = package.size {
                        Text(size).font(.caption2).foregroundStyle(.tertiary)
                    } else {
                        Text("File not included in this build").font(.caption2).foregroundStyle(.orange)
                    }
                }
            }

            Spacer()

            if sending == package.id {
                ProgressView()
            } else {
                Button("Send") {
                    Haptics.tap()
                    Task { await send(package) }
                }
                .buttonStyle(.bordered)
                .disabled(sending != nil || link.consoleIP.isEmpty || package.url == nil)
                .accessibilityIdentifier("send-\(package.id)")
            }
        }
    }

    private func send(_ package: Package) async {
        guard sending == nil, let url = package.url, let data = try? Data(contentsOf: url) else { return }
        sending = package.id
        outcomes[package.id] = nil
        error = nil
        let result = await link.uploadELF(data: data)
        sending = nil
        outcomes[package.id] = result.ok ? .sent : .failed
        if result.ok {
            Haptics.success()
        } else {
            Haptics.error()
            error = result.error
        }
    }
}
