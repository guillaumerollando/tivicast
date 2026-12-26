import Foundation

/// Favori d'une série : un marque-page qui avance tout seul (`Library.bookmarkFor` et `advanceBookmark` d'Android).
extension Library {
    /// Le favori de cette page, ou de la série dont elle est un épisode.
    func followed(_ url: String) -> Bookmark? {
        if let b = bookmarks.first(where: { $0.url == url }) { return b }
        let k = Episodes.seriesKey(url)
        return bookmarks.first { $0.key == k }
    }

    /// Ce que devient le marque-page si on regarde cette page : la série et l'épisode, ou nil s'il ne bouge pas (page pas
    /// suivie, favori de site, même épisode). [onlyForward] : seulement si l'épisode est plus loin.
    func nextMark(_ url: String, onlyForward: Bool) -> (title: String, episode: Int)? {
        guard let b = followed(url), !b.isSite, b.url != url, let ep = Episodes.find(url)?.number else { return nil }
        if onlyForward {
            guard let old = b.episode, ep > old else { return nil }
        }
        return (b.title, ep)
    }
}
