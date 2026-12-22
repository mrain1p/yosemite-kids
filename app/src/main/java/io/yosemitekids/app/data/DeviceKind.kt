package io.yosemitekids.app.data

/**
 * The form factor a device reports on `/status` (`kind`).
 *
 * Three answers, deliberately coarse: a TV is what leanback mode says it is,
 * and the tablet/phone line is the 600dp one Android itself draws. Anything
 * finer would be a guess, and the list this feeds shows no badge sooner
 * than a wrong one.
 */
object DeviceKind {
    const val TV = "tv"
    const val TABLET = "tablet"
    const val PHONE = "phone"

    fun of(context: android.content.Context): String {
        val cfg = context.resources.configuration
        // The application's context, as formFactorOf explains: the manager
        // keeps whatever it was asked through.
        val tv = (context.applicationContext.getSystemService(android.content.Context.UI_MODE_SERVICE)
            as? android.app.UiModeManager)?.currentModeType ==
            android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
        return when {
            tv -> TV
            cfg.smallestScreenWidthDp >= 600 -> TABLET
            else -> PHONE
        }
    }
}
