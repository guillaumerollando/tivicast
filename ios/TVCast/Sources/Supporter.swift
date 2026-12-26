import SwiftUI
import StoreKit

/// Le pack soutien (comme Android, `Supporter` / `SupportStore`) : un achat unique et volontaire qui ajoute des touches
/// de style (couleurs, fond OLED, écran d'attente de la télé, icônes, Ambiance personnalisée). Rien d'utile n'en dépend :
/// l'appli reste entière et sans pub pour tout le monde. Achat par StoreKit 2 ; un remboursement le retire.
@MainActor
final class Supporter: ObservableObject {
    static let shared = Supporter()
    /// Produit « achat non consommable » à créer sur App Store Connect (même nom que sur Google Play).
    static let productId = "pack_soutien"

    @Published private(set) var unlocked: Bool
    /// Prix affiché par la boutique (« 2,99 € »), dès qu'il est connu.
    @Published private(set) var price: String?
    @Published private(set) var buying = false
    @Published var message: String?

    private var product: Product?
    private var updates: Task<Void, Never>?

    init() {
        // Retenu sur le téléphone (marche hors ligne), revérifié auprès d'Apple à chaque ouverture.
        unlocked = UserDefaults.standard.bool(forKey: "pack")
        updates = Task { [weak self] in
            for await result in Transaction.updates {
                if case .verified(let t) = result {
                    await t.finish()
                    await self?.refresh()
                }
            }
        }
        Task { await load(); await refresh() }
    }

    func load() async {
        guard product == nil, let p = try? await Product.products(for: [Self.productId]).first else { return }
        product = p
        price = p.displayPrice
    }

    /// Revérifie l'achat auprès d'Apple (remboursé : le pack se referme, sans rien effacer des choix).
    func refresh() async {
        var owned = false
        for await result in Transaction.currentEntitlements {
            if case .verified(let t) = result, t.productID == Self.productId, t.revocationDate == nil { owned = true }
        }
        set(owned)
    }

    /// Ouvre la fenêtre d'achat d'Apple.
    func buy() {
        message = nil
        Task {
            await load()
            guard let product else { message = tr("pack_unavailable"); return }
            buying = true
            defer { buying = false }
            do {
                switch try await product.purchase() {
                case .success(.verified(let t)):
                    await t.finish()
                    set(true)
                case .pending:
                    // Accord d'un parent, banque : l'achat arrivera plus tard par Transaction.updates.
                    message = tr("ios_pack_pending")
                case .success(.unverified):
                    message = tr("pack_unavailable")
                case .userCancelled:
                    break
                @unknown default:
                    break
                }
            } catch {
                message = tr("pack_unavailable")
            }
        }
    }

    /// « Restaurer l'achat » (exigé par Apple) : resynchronise avec l'App Store.
    func restore() {
        message = nil
        Task {
            do {
                try await AppStore.sync()
            } catch StoreKitError.userCancelled {
                return
            } catch {
                await refresh()
                if !unlocked { message = tr("pack_unavailable") }
                return
            }
            await refresh()
            if !unlocked { message = tr("ios_pack_none") }
        }
    }

    private func set(_ on: Bool) {
        guard on != unlocked else { return }
        unlocked = on
        UserDefaults.standard.set(on, forKey: "pack")
        Look.shared.packChanged()
    }
}
