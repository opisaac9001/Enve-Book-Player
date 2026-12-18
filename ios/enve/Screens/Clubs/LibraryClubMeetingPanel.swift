#if os(iOS)
import SwiftUI
import UniformTypeIdentifiers

struct LibraryClubMeetingPanel: View {
    let model: LibraryClubRoomModel
    let read: LibraryClub.Read

    @State private var confirmCancel = false
    @State private var startsAt = Date.now.addingTimeInterval(86400)
    @State private var point = 50

    var body: some View {
        ClubPanel {
            if let meeting = read.meeting {
                scheduled(meeting)
            } else if model.host {
                DisclosureGroup("Schedule a meeting") {
                    DatePicker("Starts", selection: $startsAt, in: Date.now...)
                    Picker("Discuss through", selection: $point) {
                        ForEach(LibraryClub.Read.checkpoints, id: \.self) { checkpoint in
                            Text(checkpoint == 0 ? "Before reading" : "\(checkpoint)%").tag(checkpoint)
                        }
                    }
                    .pickerStyle(.menu)
                    EmberButton(title: "Schedule", systemImage: "calendar.badge.plus") {
                        model.update(.plan(read.id, startsAt: startsAt, checkpoint: point))
                    }
                    .clubDisabled(startsAt <= .now)
                }
            }
        }
    }

    @ViewBuilder private func scheduled(_ meeting: LibraryClub.Meeting) -> some View {
        let upcoming = meeting.startsAt > .now
        Overline(upcoming ? "Next meeting" : "Past meeting")
        Text(meeting.startsAt.formatted(date: .abbreviated, time: .shortened))
            .font(.hearthDisplay(21, weight: .medium))
        let topic = meeting.checkpoint == 0 ? "Before reading" : "Through \(meeting.checkpoint)%"
        ClubNote("\(topic) · \(meeting.going) going")
        if upcoming {
            let remaining = meeting.checkpoint - max(read.progress, read.offline)
            if remaining > 0 { ClubNote("Read or listen to \(remaining)% more to reach this checkpoint.") }
            QuietButton(title: meeting.attending ? "Going · Withdraw" : "Count me in",
                        systemImage: meeting.attending ? "checkmark.circle" : "person.badge.plus") {
                model.update(.attend(read.id, meeting: meeting.id, attending: !meeting.attending))
            }
            ShareLink(item: ClubCalendarFile(meeting: meeting), preview: SharePreview("Book club meeting")) {
                Label("Share calendar event", systemImage: "calendar").frame(minHeight: 44)
            }
        }
        if model.host {
            Button(upcoming ? "Cancel meeting" : "Clear meeting", role: .destructive) { confirmCancel = true }
                .frame(minHeight: 44)
                .confirmationDialog("Clear this meeting and all RSVPs?", isPresented: $confirmCancel, titleVisibility: .visible) {
                    Button("Clear meeting", role: .destructive) { model.update(.cancel(read.id, meeting: meeting.id)) }
                } message: {
                    Text("Shared calendar files won’t update.")
                }
        }
    }
}

private nonisolated struct ClubCalendarFile: Transferable {
    let meeting: LibraryClub.Meeting

    static var transferRepresentation: some TransferRepresentation {
        DataRepresentation(exportedContentType: UTType(filenameExtension: "ics") ?? .data) { (event: ClubCalendarFile) in
            event.data
        }
        .suggestedFileName("Book club.ics")
    }

    private var data: Data {
        func stamp(_ date: Date) -> String {
            date.ISO8601Format().replacingOccurrences(of: "-", with: "").replacingOccurrences(of: ":", with: "")
        }
        let topic = meeting.checkpoint == 0 ? "Before reading" : "Through \(meeting.checkpoint)%"
        let start = stamp(meeting.startsAt)
        let lines = [
            "BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Enve//Book Clubs//EN", "BEGIN:VEVENT",
            "UID:\(meeting.id)-\(start)@clubs.enve", "DTSTAMP:\(stamp(.now))",
            "DTSTART:\(start)", "DURATION:PT1H", "SUMMARY:Book club meeting", "DESCRIPTION:\(topic)",
            "END:VEVENT", "END:VCALENDAR", ""
        ]
        return Data(lines.joined(separator: "\r\n").utf8)
    }
}
#endif
