import SwiftUI

struct PlaylistsView: View {
    @EnvironmentObject var model: AppModel
    @EnvironmentObject var store: PlaylistStore
    @Environment(\.dismiss) private var dismiss
    @State private var adding: PlaylistSource?

    private func play(_ c: Channel) {
        dismiss()
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) { model.cast(c.media) }
    }

    var body: some View {
        NavigationStack {
            List {
                ForEach(store.sources) { s in
                    NavigationLink(s.name) {
                        if s.xtream {
                            List {
                                NavigationLink("Canali in diretta") { ChannelsLoader(source: s, movies: false, play: play) }
                                NavigationLink("Film") { ChannelsLoader(source: s, movies: true, play: play) }
                            }
                            .navigationTitle(s.name)
                        } else {
                            ChannelsLoader(source: s, movies: false, play: play)
                        }
                    }
                    .swipeActions {
                        Button("Elimina", role: .destructive) { store.delete(s) }
                        Button("Aggiorna") { store.forget(s); model.toast("La lista verrà riscaricata") }
                    }
                }
                NavigationLink("★ Preferiti") {
                    ChannelList(title: "Preferiti", channels: store.favorites, play: play)
                }
            }
            .navigationTitle("Le mie liste")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Chiudi") { dismiss() } }
                ToolbarItem(placement: .primaryAction) {
                    Menu("+ Aggiungi") {
                        Button("Link M3U / M3U8") { adding = PlaylistSource(name: "", url: "") }
                        Button("Account Xtream") { adding = PlaylistSource(name: "", url: "", xtream: true) }
                    }
                }
            }
            .sheet(item: $adding) { source in AddSourceView(source: source).environmentObject(store) }
        }
    }
}

struct AddSourceView: View {
    @EnvironmentObject var store: PlaylistStore
    @Environment(\.dismiss) private var dismiss
    @State var source: PlaylistSource

    var body: some View {
        NavigationStack {
            Form {
                TextField("Nome", text: $source.name)
                Group {
                    TextField(source.xtream ? "Server (http://host:porta)" : "Link della lista", text: $source.url)
                        .keyboardType(.URL)
                    if source.xtream {
                        TextField("Username", text: $source.user)
                        SecureField("Password", text: $source.pass)
                    }
                }
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
            }
            .navigationTitle(source.xtream ? "Account Xtream" : "Lista M3U")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Annulla") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Salva") {
                        var s = source
                        var link = s.url.trimmingCharacters(in: .whitespacesAndNewlines)
                        if !link.lowercased().hasPrefix("http") { link = "http://" + link }
                        while link.hasSuffix("/") { link.removeLast() }
                        s.url = link
                        if s.name.isEmpty { s.name = "Lista" }
                        store.sources.append(s)
                        dismiss()
                    }
                    .disabled(source.url.isEmpty)
                }
            }
        }
    }
}

struct ChannelsLoader: View {
    @EnvironmentObject var store: PlaylistStore
    let source: PlaylistSource
    let movies: Bool
    let play: (Channel) -> Void
    @State private var channels: [Channel]?
    @State private var note: String?

    var body: some View {
        Group {
            if let channels {
                CategoryList(title: source.name, channels: channels, play: play)
                    .safeAreaInset(edge: .bottom) {
                        if let note { Text(note).font(.caption).padding(6) }
                    }
            } else if let note {
                Text(note).padding()
            } else {
                ProgressView("Caricamento...")
            }
        }
        .task {
            guard channels == nil else { return }
            do {
                let (list, offline) = try await store.channels(source, movies: movies)
                if list.isEmpty { note = "Nessun canale trovato" } else {
                    channels = list
                    if offline { note = "Server non raggiungibile: uso la copia salvata" }
                }
            } catch {
                note = "Errore di caricamento: \(error.localizedDescription)"
            }
        }
    }
}

struct CategoryList: View {
    let title: String
    let channels: [Channel]
    let play: (Channel) -> Void
    @State private var search = ""

    private var groups: [(String, [Channel])] {
        var order: [String] = []
        var map: [String: [Channel]] = [:]
        for c in channels {
            if map[c.group] == nil { order.append(c.group) }
            map[c.group, default: []].append(c)
        }
        return order.map { ($0, map[$0] ?? []) }
    }

    var body: some View {
        List {
            NavigationLink("Tutti (\(channels.count))") { ChannelList(title: title, channels: channels, play: play) }
            ForEach(groups.filter { search.isEmpty || $0.0.localizedCaseInsensitiveContains(search) }, id: \.0) { group in
                NavigationLink("\(group.0) (\(group.1.count))") { ChannelList(title: group.0, channels: group.1, play: play) }
            }
        }
        .searchable(text: $search, prompt: "Cerca...")
        .navigationTitle(title)
    }
}

struct ChannelList: View {
    @EnvironmentObject var store: PlaylistStore
    let title: String
    let channels: [Channel]
    let play: (Channel) -> Void
    @State private var search = ""

    var body: some View {
        let shown = search.isEmpty ? channels : channels.filter { $0.name.localizedCaseInsensitiveContains(search) }
        List(Array(shown.enumerated()), id: \.offset) { item in
            let c = item.element
            HStack {
                Button(c.name) { play(c) }.foregroundStyle(.primary)
                Spacer()
                Button { store.toggleFavorite(c) } label: {
                    Image(systemName: store.favorites.contains { $0.url == c.url } ? "star.fill" : "star")
                }
            }
            .buttonStyle(.borderless)
        }
        .searchable(text: $search, prompt: "Cerca...")
        .navigationTitle(title)
    }
}
