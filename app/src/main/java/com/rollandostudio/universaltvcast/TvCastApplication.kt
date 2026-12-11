package com.rollandostudio.universaltvcast

import android.app.Application
import com.rollandostudio.universaltvcast.cast.TvCast
import com.rollandostudio.universaltvcast.data.Library
import com.rollandostudio.universaltvcast.data.SupportStore
import com.rollandostudio.universaltvcast.link.PhoneLink
import com.rollandostudio.universaltvcast.ui.WidgetKit

/** L'appli au démarrage : le moteur, le lien avec la télé, le pack soutien, et les widgets tenus à jour. */
class TvCastApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        com.rollandostudio.universaltvcast.data.CrashLog.install(this)
        TvCast.init(this)
        PhoneLink.init(this)
        SupportStore.prepare(this)
        val app = this
        Library.onChanged = { WidgetKit.refresh(app) }
        WidgetKit.refresh(app)
    }
}
