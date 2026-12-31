import Foundation

struct HearthRoom: Codable, Equatable, Sendable {
    enum Shelves: String, Codable, CaseIterable, Sendable {
        case walnut, oak, glass, ebony

        var title: String { rawValue.capitalized }
    }

    enum Material: String, Codable, CaseIterable, Sendable {
        case cloth, leather, paper, vintage

        var title: String { rawValue.capitalized }
    }

    enum Ornament: String, Codable, CaseIterable, Sendable {
        case assorted, plant, lamp, hourglass
        case bare = "none"

        var title: String {
            switch self {
            case .assorted: "Assorted"
            case .plant: "Plant only"
            case .lamp: "Lamp only"
            case .hourglass: "Hourglass only"
            case .bare: "None"
            }
        }
    }

    enum Season: String, Codable, CaseIterable, Sendable {
        case automatic, spring, summer, autumn, winter, off

        var title: String { rawValue.capitalized }

        func resolved(on date: Date, calendar: Calendar) -> Season? {
            switch self {
            case .off: return nil
            case .automatic:
                switch calendar.component(.month, from: date) {
                case 3...5: return .spring
                case 6...8: return .summer
                case 9...11: return .autumn
                default: return .winter
                }
            default: return self
            }
        }
    }

    enum Furniture: String, Codable, Sendable {
        case furnished, reading, minimal
    }

    enum Architecture: String, Codable, Sendable {
        case automatic, observatory, abbey, conservatory
    }

    enum Object: String, Codable, CaseIterable, Identifiable, Sendable {
        case lamp, plant, hourglass, trophy, calendar, quote, stack, envelope

        var id: String { rawValue }

        static let available: [Object] = allCases.filter { $0 != .envelope }

        var title: String {
            switch self {
            case .lamp: "Lamp"
            case .plant: "Plant"
            case .hourglass: "Hourglass"
            case .trophy: "Trophy"
            case .calendar: "Calendar"
            case .quote: "Framed passage"
            case .stack: "Stack"
            case .envelope: "Envelope"
            }
        }

        var systemImage: String {
            switch self {
            case .lamp: "lamp.desk"
            case .plant: "leaf"
            case .hourglass: "hourglass"
            case .trophy: "trophy"
            case .calendar: "calendar"
            case .quote: "quote.opening"
            case .stack: "books.vertical"
            case .envelope: "envelope"
            }
        }
    }

    struct Placement: Codable, Equatable, Hashable, Sendable {
        enum Row: String, Codable, CaseIterable, Identifiable, Sendable {
            case desk, arrivals, finished

            var id: String { rawValue }

            var title: String {
                switch self {
                case .desk: "On the desk"
                case .arrivals: "New arrivals"
                case .finished: "Finished"
                }
            }
        }

        enum Side: String, Codable, CaseIterable, Sendable {
            case left, right, hidden
        }

        var row: Row
        var side: Side

        var title: String {
            switch side {
            case .hidden: "Hidden"
            case .left: "\(row.title), left end"
            case .right: "\(row.title), right end"
            }
        }

        static let choices: [Placement] = Row.allCases.flatMap { row in
            [Placement(row: row, side: .left), Placement(row: row, side: .right)]
        } + [Placement(row: .desk, side: .hidden)]

        func matches(_ other: Placement) -> Bool {
            side == .hidden ? other.side == .hidden : self == other
        }
    }

    struct Placements: Codable, Equatable, Sendable {
        var lamp: Placement
        var plant: Placement
        var hourglass: Placement
        var trophy: Placement
        var calendar: Placement
        var quote: Placement
        var stack: Placement
        var envelope: Placement

        subscript(object: Object) -> Placement {
            get {
                switch object {
                case .lamp: lamp
                case .plant: plant
                case .hourglass: hourglass
                case .trophy: trophy
                case .calendar: calendar
                case .quote: quote
                case .stack: stack
                case .envelope: envelope
                }
            }
            set {
                switch object {
                case .lamp: lamp = newValue
                case .plant: plant = newValue
                case .hourglass: hourglass = newValue
                case .trophy: trophy = newValue
                case .calendar: calendar = newValue
                case .quote: quote = newValue
                case .stack: stack = newValue
                case .envelope: envelope = newValue
                }
            }
        }
    }

    static let featuredLimit = 100

    var shelves: Shelves
    var material: Material
    var ornament: Ornament
    var season: Season
    var furniture: Furniture
    var architecture: Architecture
    var featured: [Int]
    var placement: Placements

    static let standard = HearthRoom(
        shelves: .walnut,
        material: .cloth,
        ornament: .assorted,
        season: .automatic,
        furniture: .furnished,
        architecture: .automatic,
        featured: [],
        placement: Placements(
            lamp: Placement(row: .desk, side: .left),
            plant: Placement(row: .finished, side: .left),
            hourglass: Placement(row: .desk, side: .right),
            trophy: Placement(row: .finished, side: .right),
            calendar: Placement(row: .arrivals, side: .right),
            quote: Placement(row: .arrivals, side: .left),
            stack: Placement(row: .desk, side: .right),
            envelope: Placement(row: .arrivals, side: .hidden)
        )
    )

    var isWithinContract: Bool { featured.count <= Self.featuredLimit }

    var visibleObjects: [Object] {
        Object.available.filter { object in
            guard placement[object].side != .hidden else { return false }
            switch ornament {
            case .assorted: return true
            case .bare: return false
            case .plant: return object == .plant
            case .lamp: return object == .lamp
            case .hourglass: return object == .hourglass
            }
        }
    }

    func objects(in row: Placement.Row, side: Placement.Side) -> [Object] {
        visibleObjects.filter { placement[$0] == Placement(row: row, side: side) }
    }

    func adoptingWebOnlyFields(from other: HearthRoom) -> HearthRoom {
        var room = self
        room.furniture = other.furniture
        room.architecture = other.architecture
        room.featured = other.featured
        room.placement.envelope = other.placement.envelope
        return room
    }

    func resetToStandard() -> HearthRoom {
        HearthRoom.standard.adoptingWebOnlyFields(from: self)
    }

    func clearingDecorations() -> HearthRoom {
        var room = self
        room.ornament = .bare
        room.season = .off
        return room
    }
}

struct HearthRoomDevicePreferences: Codable, Equatable, Sendable {
    enum Display: String, Codable, CaseIterable, Sendable {
        case off, alongside, replacesRows

        var title: String {
            switch self {
            case .off: "Keep my Hearth as it is"
            case .alongside: "Add the room above my shelves"
            case .replacesRows: "Replace matching shelves with the room"
            }
        }
    }

    enum Lighting: String, Codable, CaseIterable, Sendable {
        case lamplight, daylight, embers

        var title: String {
            switch self {
            case .lamplight: "Lamplight"
            case .daylight: "Daylight"
            case .embers: "Embers"
            }
        }

        var next: Lighting {
            let all = Self.allCases
            return all[(all.firstIndex(of: self)! + 1) % all.count]
        }
    }

    enum Size: String, Codable, CaseIterable, Sendable {
        case compact, regular, large

        var title: String { rawValue.capitalized }

        var scale: Double {
            switch self {
            case .compact: 0.86
            case .regular: 1
            case .large: 1.18
            }
        }
    }

    struct PassageReference: Codable, Equatable, Sendable {
        let bookStableId: String
        let annotationId: String
    }

    var display: Display = .off
    var lighting: Lighting = .lamplight
    var size: Size = .regular
    var effects = true
    var privacy = false
    var stillness = false
    var trophyID: String?
    var passage: PassageReference?
    var syncConnectionID: UUID?

    func resetToStandard() -> HearthRoomDevicePreferences {
        var preferences = HearthRoomDevicePreferences()
        preferences.display = display
        preferences.trophyID = trophyID
        preferences.passage = passage
        preferences.syncConnectionID = syncConnectionID
        return preferences
    }
}

struct HearthRoomEnvelope: Equatable, Sendable {
    let revision: Int
    let room: HearthRoom?
}

enum HearthRoomSaveResult: Equatable, Sendable {
    case saved(HearthRoomEnvelope)
    case conflict
}

struct HearthRoomAccount: Sendable {
    let key: String
    let name: String
    let load: @MainActor () async throws -> HearthRoomEnvelope?
    let save: @MainActor (_ revision: Int, _ room: HearthRoom) async throws -> HearthRoomSaveResult
}
