import SwiftUI

// Les profils (`ui/ProfilesUi.kt`) : la pastille, la ligne des Réglages, la liste (un toucher pour changer, le crayon
// pour modifier), et la fenêtre « Ajouter / Modifier » (prénom, profil enfant et son âge).

/// La pastille d'un profil : son initiale sur sa couleur.
struct ProfileDot: View {
    let profile: Profiles.Profile?
    var size: CGFloat = 36

    var body: some View {
        let letter = (profile?.name.first ?? tr("profile_main").first).map { String($0).uppercased() } ?? "?"
        // Le profil de départ garde la couleur de l'appli tant qu'on ne lui en donne pas une (couleur 0).
        let color = profile.flatMap { $0.color == 0 ? nil : Color(hex: $0.color) }
        Text(letter)
            .font(.system(size: size * 0.45, weight: .bold))
            .foregroundStyle(color != nil ? Color.black.opacity(0.8) : Palette.onPrimaryContainer)
            .frame(width: size, height: size)
            .background(color ?? Palette.primaryContainer, in: Circle())
            .accessibilityHidden(true)
    }
}

/// Ligne des Réglages : le profil choisi (ou l'invitation à en ajouter). À insérer dans SettingsSheet.
struct ProfileSettingsRow: View {
    @ObservedObject private var profiles = Profiles.shared
    @State private var open = false

    var body: some View {
        let p = profiles.profile()
        Button { open = true } label: {
            HStack(spacing: 16) {
                ProfileDot(profile: p, size: 26).frame(width: 24)
                VStack(alignment: .leading, spacing: 2) {
                    Text(tr("profile_title")).font(AppFont.bodyLarge).foregroundStyle(Palette.onSurface)
                    Text(profiles.all.isEmpty && p == nil ? tr("profile_sub_none") : profiles.nameOf(profiles.current))
                        .font(AppFont.bodyMedium).foregroundStyle(Palette.muted)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.vertical, 12)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .sheet(isPresented: $open) { ProfilesSheet() }
    }
}

/// Les profils : un toucher pour changer, le crayon pour modifier, « Ajouter un profil » en bas.
struct ProfilesSheet: View {
    @ObservedObject private var profiles = Profiles.shared
    @Environment(\.dismiss) private var dismiss
    @State private var editing: Profiles.Profile?
    @State private var adding = false

    var body: some View {
        AppSheet(title: tr("profile_title")) {
            Text(tr("profile_explain")).font(AppFont.bodyMedium).foregroundStyle(Palette.muted).padding(.bottom, 4)
            row(profiles.mainShown, id: Profiles.main)
            ForEach(profiles.all) { p in row(p, id: p.id) }
            Button { adding = true } label: {
                HStack(spacing: 16) {
                    Image(systemName: "plus").font(.system(size: 18, weight: .semibold)).foregroundStyle(Palette.amber)
                        .frame(width: 36, height: 36)
                    Text(tr("profile_add")).font(AppFont.bodyLarge).foregroundStyle(Palette.onSurface)
                    Spacer()
                }
                .padding(.vertical, 8)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
        }
        .sheet(isPresented: $adding) { ProfileEditSheet(profile: nil) }
        .sheet(item: $editing) { p in ProfileEditSheet(profile: p) }
    }

    /// Une ligne : un toucher pour passer sur ce profil, le crayon pour le modifier (le profil de départ aussi, comme
    /// sur Android : nom, profil enfant ; il ne se supprime pas).
    private func row(_ p: Profiles.Profile?, id: String) -> some View {
        let main = id == Profiles.main
        return HStack(spacing: 16) {
            Button {
                profiles.switchTo(id)
                dismiss()
            } label: {
                HStack(spacing: 16) {
                    ProfileDot(profile: p)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(profiles.nameOf(id)).font(AppFont.bodyLarge).foregroundStyle(Palette.onSurface)
                        if let age = p?.maxAge {
                            Text(tr("profile_kid_until", age)).font(AppFont.bodyMedium).foregroundStyle(Palette.muted)
                        }
                    }
                    Spacer()
                    if id == profiles.current { Image(systemName: "checkmark").foregroundStyle(Palette.amber) }
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            Button { editing = main ? profiles.mainProfile : p } label: {
                Image(systemName: "pencil").foregroundStyle(Palette.muted).frame(width: 40, height: 40)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(tr("profile_edit"))
        }
        .padding(.vertical, 8)
    }
}

/// Ajouter ou modifier un profil : prénom, « Profil enfant » avec son âge, « Montrer aussi les vidéos sans âge connu ».
struct ProfileEditSheet: View {
    let profile: Profiles.Profile?
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var kid = false
    @State private var age = 10
    @State private var unknown = false
    @State private var confirmDelete = false
    @State private var ready = false

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    TextField(tr("profile_name"), text: $name)
                        .textContentType(.givenName).submitLabel(.done)
                        .font(AppFont.bodyLarge).padding(.horizontal, 14).frame(height: 52)
                        .background(Palette.surfaceHighest, in: RoundedRectangle(cornerRadius: Radius.row))
                        .onChange(of: name) { _, v in if v.count > 30 { name = String(v.prefix(30)) } }
                    SwitchRow(icon: "figure.and.child.holdinghands", title: tr("profile_kid"), sub: tr("profile_kid_sub"), on: $kid)
                    if kid {
                        HStack(spacing: Metrics.chipGap) {
                            ForEach(Profiles.ages, id: \.self) { a in
                                Chip(label: tr("profile_age_n", a), selected: age == a) { age = a }
                            }
                        }
                        // Vidéos dont l'âge est inconnu (vidéos perso, fichiers non reconnus) : cachées, sauf si on les permet.
                        SwitchRow(icon: "questionmark.video", title: tr("profile_unknown"), sub: tr("profile_unknown_sub"), on: $unknown)
                    }
                    if let p = profile, p.id != Profiles.main {
                        Button(role: .destructive) { confirmDelete = true } label: {
                            Text(tr("profile_delete")).font(AppFont.labelLarge).foregroundStyle(Palette.error)
                        }
                        .padding(.top, 8)
                    }
                }
                .padding(Metrics.sheetEdge)
            }
            .background(Palette.surfaceLow.ignoresSafeArea())
            .navigationTitle(tr(profile == nil ? "profile_add" : "profile_edit"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(tr("action_cancel")) { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(tr("profile_save")) { save() }
                        .disabled(profile?.id != Profiles.main && name.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
            .alert(tr("profile_delete_q", profile?.name ?? ""), isPresented: $confirmDelete) {
                Button(tr("action_cancel"), role: .cancel) {}
                Button(tr("profile_delete"), role: .destructive) {
                    if let p = profile { Profiles.shared.remove(p.id) }
                    dismiss()
                }
            } message: { Text(tr("profile_delete_sub")) }
        }
        .presentationDetents([.medium, .large])
        .presentationBackground(Palette.surfaceLow)
        .onAppear {
            guard !ready else { return }
            ready = true
            name = profile?.name ?? ""
            kid = profile?.kid == true
            age = profile?.maxAge ?? 10
            unknown = profile?.showUnknown == true
        }
    }

    private func save() {
        let max = kid ? age : nil
        if let p = profile { Profiles.shared.edit(p.id, name: name, maxAge: max, showUnknown: unknown) }
        else { Profiles.shared.add(name: name, maxAge: max, showUnknown: unknown) }
        // Un profil enfant : l'âge conseillé de chaque titre de la vidéothèque est cherché.
        if kid { Videotheque.shared.refreshAges() }
        dismiss()
    }
}
