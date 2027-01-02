#if os(iOS)
import Foundation

enum AlignedAudioChapters {
    typealias Link = (href: String, title: String)

    private static func path(_ href: String) -> String {
        EPUB3SMILParser.normalizedResourcePath(String(href.prefix { $0 != "?" }))
    }

    static func build(timeline: MediaOverlayTimeline, toc: [Link], spine: [Link]) -> [Chapter] {
        let clips = timeline.clips
        let documents = Dictionary(grouping: clips.indices) { path(clips[$0].textHref) }
        func document(_ href: String) -> String? {
            let key = path(href)
            if documents[key] != nil { return key }
            let matches = documents.keys.filter { $0.hasSuffix("/" + key) || key.hasSuffix("/" + $0) }
            return matches.count == 1 ? matches.first : nil
        }
        var titles: [String: String] = [:]
        for link in spine {
            if let key = document(link.href) { titles[key] = link.title }
        }
        var links: [String: [Link]] = [:]
        for link in toc where !link.title.isEmpty {
            if let key = document(link.href) { links[key, default: []].append(link) }
        }
        var starts: [Double: String] = [:]
        for (key, indices) in documents {
            guard let first = indices.first else { continue }
            let entries = links[key] ?? []
            var anchors: [String: Int] = [:]
            if entries.contains(where: { $0.href.contains("#") }) {
                for index in indices {
                    let clip = clips[index]
                    for id in [clip.fragmentId, clip.sentenceFragment, clip.paragraphFragment].compactMap({ $0 }) where anchors[id] == nil {
                        anchors[id] = index
                    }
                }
            }
            var found = false
            for entry in entries {
                let fragment = entry.href.components(separatedBy: "#").dropFirst().first ?? ""
                guard let index = fragment.isEmpty ? first : anchors[fragment.removingPercentEncoding ?? fragment] else { continue }
                let start = timeline.clipTimings[index].audioStart
                if starts[start] == nil { starts[start] = entry.title }
                found = true
            }
            if !found {
                let start = timeline.clipTimings[first].audioStart
                let title = entries.count == 1 ? entries[0].title : titles[key] ?? ""
                if starts[start] == nil { starts[start] = title }
            }
        }
        let duration = timeline.totalAudioDuration
        let times = starts.keys.filter { $0 >= 0 && $0 < duration }.sorted()
        return times.enumerated().map { index, start in
            let title = starts[start] ?? ""
            return Chapter(id: "overlay-\(index)", start: start, end: index + 1 < times.count ? times[index + 1] : duration,
                           title: title.isEmpty ? "Chapter \(index + 1)" : title, index: index)
        }
    }

    static func matchingTimeline(_ timeline: MediaOverlayTimeline, tracks: [AudioTrack]) -> MediaOverlayTimeline? {
        guard !tracks.isEmpty, tracks.count == timeline.audioFiles.count else { return nil }
        var durations: [String: Double] = [:]
        var seen = Set<String>()
        for (index, track) in tracks.sorted(by: { $0.index < $1.index }).enumerated() {
            let file = timeline.audioFiles[index]
            let source = (path(file.source) as NSString).lastPathComponent
            let name = (path(track.filePath ?? track.contentUrl ?? "") as NSString).lastPathComponent
            let numbered = (name as NSString).deletingPathExtension == String(format: "%05d-00001", index)
                && (source as NSString).deletingPathExtension == String(format: "00001-%05d", index + 1)
            guard !source.isEmpty, seen.insert(source).inserted, name == source || numbered,
                track.duration > 0, abs(file.duration - track.duration) <= 1
            else { return nil }
            durations[file.source] = track.duration
        }
        guard timeline.clips.allSatisfy({ $0.clipEnd <= (durations[$0.audioSrc] ?? 0) + 0.001 }) else { return nil }
        return MediaOverlayTimeline(clips: timeline.clips, audioDurationsBySource: durations)
    }

    private static func placeholder(_ title: String) -> Bool {
        let value = title.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return value.isEmpty || value.range(of: #"^(chapter|track)\s*\d+$|\.(m4b|m4a|mp3|aac|flac|ogg|opus|wav)$"#, options: .regularExpression) != nil
    }

    static func merge(_ original: [Chapter], with aligned: [Chapter]) -> [Chapter] {
        guard let duration = aligned.last?.end else { return original }
        var starts = Set<Double>()
        let usable = original.filter {
            $0.start >= 0 && $0.start < duration && $0.end > $0.start && starts.insert($0.start).inserted
        }
        var result = usable
        for cue in aligned {
            if let i = result.firstIndex(where: { abs($0.start - cue.start) <= 1 }) {
                let old = result[i]
                if placeholder(old.title), !placeholder(cue.title) {
                    result[i] = Chapter(id: old.id, start: old.start, end: old.end, title: cue.title, index: old.index)
                }
            } else if !usable.contains(where: { $0.start < cue.start && cue.start < $0.end && !placeholder($0.title) && usable.count > 1 }) {
                result.append(cue)
            }
        }
        guard result != usable else { return original }
        result.sort { $0.start < $1.start }
        var ids = Set<String>()
        return result.enumerated().map { index, chapter in
            var id = chapter.id
            while !ids.insert(id).inserted { id += "-aligned" }
            return Chapter(id: id, start: chapter.start, end: index + 1 < result.count ? result[index + 1].start : duration,
                           title: chapter.title, index: index)
        }
    }
}
#endif
