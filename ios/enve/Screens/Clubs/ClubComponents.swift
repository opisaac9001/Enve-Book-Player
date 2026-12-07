#if os(iOS)
import SwiftUI

struct ClubPage<Content: View>: View {
    @Environment(\.hearth) private var hearth
    @ViewBuilder let content: Content

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) { content }
                .frame(maxWidth: 680)
                .padding(.horizontal, 24)
                .padding(.vertical, 22)
                .frame(maxWidth: .infinity, alignment: .top)
        }
        .scrollDismissesKeyboard(.interactively)
        .background(HearthBackground())
        .foregroundStyle(hearth.text)
    }
}

struct ClubHeading: View {
    let overline: String
    let title: String
    @Environment(\.hearth) private var hearth

    var body: some View {
        VStack(alignment: .leading, spacing: 7) {
            Overline(overline)
            Text(title).font(.hearthScreenTitle).foregroundStyle(hearth.text)
                .accessibilityAddTraits(.isHeader)
        }
    }
}

struct ClubPanel<Content: View>: View {
    @Environment(\.hearth) private var hearth
    @ViewBuilder let content: Content

    var body: some View {
        VStack(alignment: .leading, spacing: 10) { content }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(16)
            .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: 15))
            .overlay(RoundedRectangle(cornerRadius: 15).strokeBorder(hearth.hairline))
    }
}

struct ClubErrorLine: View {
    var message: String
    @Environment(\.hearth) private var hearth

    var body: some View {
        Label(message, systemImage: "exclamationmark.circle")
            .font(.hearthUI(15))
            .foregroundStyle(hearth.statusError)
            .fixedSize(horizontal: false, vertical: true)
    }
}

struct ClubNote: View {
    let text: String
    @Environment(\.hearth) private var hearth

    init(_ text: String) { self.text = text }

    var body: some View {
        Text(text)
            .font(.hearthCaption)
            .foregroundStyle(hearth.textSecondary)
            .fixedSize(horizontal: false, vertical: true)
    }
}

struct ClubField: View {
    enum Kind { case name, address, username, password, newPassword, secret, code }

    let label: String
    @Binding var text: String
    var prompt = ""
    var kind = Kind.name
    var focus: FocusState<Bool>.Binding? = nil
    let identifier: String

    @Environment(\.hearth) private var hearth

    var body: some View {
        VStack(alignment: .leading, spacing: 7) {
            Overline(label).accessibilityHidden(true)
            focusable
                .font(.hearthBody)
                .foregroundStyle(hearth.text)
                .padding(.horizontal, 14)
                .padding(.vertical, 11)
                .frame(minHeight: 44)
                .background {
                    HearthChromeBackground(shape: .rounded(12), fill: hearth.bg, stroke: hearth.hairline, tint: hearth.bgElevated)
                }
                .accessibilityLabel(label)
                .accessibilityIdentifier(identifier)
        }
    }

    @ViewBuilder private var focusable: some View {
        if let focus { field.focused(focus) } else { field }
    }

    @ViewBuilder private var field: some View {
        switch kind {
        case .name:
            TextField(prompt, text: $text).textContentType(.nickname).autocorrectionDisabled()
        case .address:
            TextField(prompt, text: $text).keyboardType(.URL).textContentType(.URL)
                .textInputAutocapitalization(.never).autocorrectionDisabled()
        case .username:
            TextField(prompt, text: $text).textContentType(.username)
                .textInputAutocapitalization(.never).autocorrectionDisabled()
        case .password:
            SecureField(prompt, text: $text).textContentType(.password)
        case .newPassword:
            SecureField(prompt, text: $text).textContentType(.newPassword)
        case .secret:
            SecureField(prompt, text: $text).textInputAutocapitalization(.characters).autocorrectionDisabled()
        case .code:
            TextField(prompt, text: $text).textInputAutocapitalization(.characters).autocorrectionDisabled()
        }
    }
}

struct ClubDestinationCard: View {
    let origin: ClubOrigin
    var discovery: ClubInstanceDiscovery?
    var overline = "Server"

    @Environment(\.hearth) private var hearth

    var body: some View {
        ClubPanel {
            Overline(overline)
            if let name = discovery?.name {
                Text(name).font(.hearthDisplay(20, weight: .semibold)).foregroundStyle(hearth.text)
            }
            Text(origin.string)
                .font(.hearthUI(15, weight: .medium).monospaced())
                .foregroundStyle(hearth.text)
                .textSelection(.enabled)
                .accessibilityLabel("Address \(origin.string)")
                .accessibilityIdentifier("clubs-destination-address")
            Label {
                Text(origin.isEncrypted ? "Encrypted connection" : "Not encrypted. Use only on a network you trust.")
            } icon: {
                Image(systemName: origin.isEncrypted ? "lock.fill" : "lock.open")
            }
            .font(.hearthCaption)
            .foregroundStyle(origin.isEncrypted ? hearth.textSecondary : hearth.statusWarn)
            if let discovery {
                ClubNote(discovery.registration.summary)
            }
        }
        .accessibilityElement(children: .contain)
    }
}

struct ClubRecoveryKeyText: View {
    let key: String
    @Environment(\.hearth) private var hearth

    var body: some View {
        Text(key.clubGrouped)
            .font(.hearthUI(16, weight: .medium).monospaced())
            .foregroundStyle(hearth.text)
            .textSelection(.enabled)
            .accessibilityLabel("Recovery key")
            .accessibilityValue(key.map(String.init).joined(separator: " "))
            .accessibilityIdentifier("clubs-recovery-key")
    }
}

extension ClubRegistration {
    var summary: String {
        switch self {
        case .open: "Anyone with this address can create a profile."
        case .invite: "New profiles need a sign-up invitation from an administrator."
        case .closed: "This server isn’t accepting new profiles."
        }
    }
}

extension ClubRole {
    var title: String {
        switch self {
        case .member: "Member"
        case .host: "Host"
        case .admin: "Administrator"
        }
    }
}

extension Error {
    /// Nil for a cancelled request, which is never shown to the member.
    var clubMessage: String? {
        if self is CancellationError || (self as? URLError)?.code == .cancelled { return nil }
        return localizedDescription
    }

    /// A read that fails this way means the account, membership or item is gone, so content already on screen is stale.
    var clubRevokesAccess: Bool {
        (self as? ClubsResponseError).map { [401, 403, 404].contains($0.status) } ?? false
    }
}

extension View {
    func clubDisabled(_ disabled: Bool) -> some View {
        self.disabled(disabled).opacity(disabled ? 0.5 : 1)
    }
}

extension String {
    var clubTrimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }
    var clubOptional: String? { clubTrimmed.isEmpty ? nil : clubTrimmed }

    fileprivate var clubGrouped: String {
        stride(from: 0, to: count, by: 4).map { offset in
            let start = index(startIndex, offsetBy: offset)
            return String(self[start..<(index(start, offsetBy: 4, limitedBy: endIndex) ?? endIndex)])
        }.joined(separator: " ")
    }
}
#endif
