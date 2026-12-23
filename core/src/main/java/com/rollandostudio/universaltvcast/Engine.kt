package com.rollandostudio.universaltvcast

import android.content.Context
import com.rollandostudio.universaltvcast.cast.Ambiance
import com.rollandostudio.universaltvcast.data.Available
import com.rollandostudio.universaltvcast.data.Downloads
import com.rollandostudio.universaltvcast.data.Library
import com.rollandostudio.universaltvcast.data.Look
import com.rollandostudio.universaltvcast.data.Profiles
import com.rollandostudio.universaltvcast.data.ReviewPrompt
import com.rollandostudio.universaltvcast.lan.Catalog
import com.rollandostudio.universaltvcast.lan.LanStore
import com.rollandostudio.universaltvcast.lan.Localized
import com.rollandostudio.universaltvcast.lan.Smb
import com.rollandostudio.universaltvcast.lan.Tmdb
import com.rollandostudio.universaltvcast.lan.Videotheque
import com.rollandostudio.universaltvcast.pc.Pc

/**
 * Le démarrage du moteur, en un seul endroit et dans l'ordre : appelé par le fournisseur de fichiers du réseau
 * (lan/SmbProvider, qu'Android crée avant les écrans) et par TvCast.init. Une seule fois par lancement.
 */
object Engine {
    @Volatile private var started = false

    fun init(ctx: Context) {
        if (started) return
        synchronized(this) {
            if (started) return
            val app = ctx.applicationContext
            Smb.init(app) // avant tout le reste : le réseau sert aux autres
            Pc.init(app)
            Profiles.init(app) // avant « vu » et l'historique, propres à chaque profil
            com.rollandostudio.universaltvcast.data.Watchlist.init(app) // « À voir », une liste par profil
            LanStore.init(app)
            Catalog.init(app)
            ReviewPrompt.init(app)
            Look.init(app)
            Ambiance.init(app)
            Localized.init(app)
            Tmdb.init(app)
            Available.init(app) // avant la vidéothèque, qui la nourrit
            com.rollandostudio.universaltvcast.lan.Presence.init(app)
            Videotheque.init(app)
            Downloads.init(app)
            started = true
        }
    }

    /** Écrit tout de suite ce qui attend (avancement de la lecture, des téléchargements) : avant une copie. */
    fun flush() {
        Library.flush()
        LanStore.flush()
        Downloads.flush()
    }
}
